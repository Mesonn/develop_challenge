package io.github.mesonn.dicomgateway.study;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import io.github.mesonn.dicomgateway.dms.DmsClient;
import io.github.mesonn.dicomgateway.ingest.IncomingInstanceStore;
import io.github.mesonn.dicomgateway.registry.ArchiveRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * What happens to a complete study: pack it, upload it to the DMS, and only after the DMS confirmed the document,
 * record it in the archive registry and delete the received files. If anything fails, the exception goes back to the
 * tracker, the files stay in incoming/ and the whole study is tried again after the next quiet period.
 *
 * Instances that arrive after their study was archived go into a supplement document ({@code <StudyUID>_part2.zip},
 * ...) with the same properties, so a search by Study UID finds every part. The alternative, a new version of the
 * first document, would mean downloading the whole study (possibly gigabytes) to add one image.
 */
@Component
public class StudyArchiver implements CompletedStudyHandler {

    private static final Logger log = LoggerFactory.getLogger(StudyArchiver.class);

    private final StudyPackager packager;
    private final DmsClient dms;
    private final IncomingInstanceStore store;
    private final ArchiveRegistry registry;

    public StudyArchiver(StudyPackager packager, DmsClient dms, IncomingInstanceStore store, ArchiveRegistry registry) {
        this.packager = packager;
        this.dms = dms;
        this.store = store;
        this.registry = registry;
    }

    @Override
    public void studyComplete(String studyInstanceUid) throws IOException {
        removeAlreadyArchived(studyInstanceUid);
        Optional<StudyPackage> packed = packager.pack(studyInstanceUid);
        if (packed.isEmpty()) {
            log.info("Study {} has no instances waiting, nothing to archive", studyInstanceUid);
            return;
        }
        StudyPackage study = packed.get();
        try {
            int part = registry.documentIds(studyInstanceUid).size() + 1;
            String filename = part == 1 ? studyInstanceUid + ".zip" : studyInstanceUid + "_part" + part + ".zip";
            log.info("Uploading {} ({} KB) to the DMS as {}", study.metadata(), study.zipSize() / 1024, filename);
            String documentId = dms.archive(study, filename);
            // Only now, with the document confirmed by the DMS (201 Created): first remember, then delete.
            registry.recordArchived(studyInstanceUid, study.sopInstanceUids(), documentId);
            store.deleteArchived(studyInstanceUid, study.instanceFiles());
            log.info("Archived study {} as DMS document {} ({} instances)",
                    studyInstanceUid, documentId, study.metadata().instanceCount());
        } finally {
            Files.deleteIfExists(study.zipFile()); // rebuilt from the instance files if the study is tried again
        }
    }

    /**
     * Files whose instance is already in the DMS are deleted instead of uploaded again. They exist after a crash
     * between the registry write and the file deletion, or when an instance was re-delivered at the very moment its
     * study was archived.
     */
    private void removeAlreadyArchived(String studyInstanceUid) throws IOException {
        List<Path> archived = store.instanceFiles(studyInstanceUid).stream()
                .filter(file -> registry.isArchived(IncomingInstanceStore.sopInstanceUid(file)))
                .toList();
        if (!archived.isEmpty()) {
            store.deleteArchived(studyInstanceUid, archived);
            log.info("Removed {} instances of study {} that are already in the DMS", archived.size(), studyInstanceUid);
        }
    }
}
