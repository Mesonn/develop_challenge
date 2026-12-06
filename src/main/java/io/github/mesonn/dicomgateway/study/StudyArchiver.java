package io.github.mesonn.dicomgateway.study;

import java.io.IOException;
import java.nio.file.Files;
import java.util.Optional;

import io.github.mesonn.dicomgateway.dms.DmsClient;
import io.github.mesonn.dicomgateway.ingest.IncomingInstanceStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * What happens to a complete study: pack it, upload it to the DMS, and only after the DMS confirmed the document,
 * delete the received files. If anything fails, the exception goes back to the tracker, the files stay in
 * incoming/ and the whole study is tried again after the next quiet period.
 */
@Component
public class StudyArchiver implements CompletedStudyHandler {

    private static final Logger log = LoggerFactory.getLogger(StudyArchiver.class);

    private final StudyPackager packager;
    private final DmsClient dms;
    private final IncomingInstanceStore store;

    public StudyArchiver(StudyPackager packager, DmsClient dms, IncomingInstanceStore store) {
        this.packager = packager;
        this.dms = dms;
        this.store = store;
    }

    @Override
    public void studyComplete(String studyInstanceUid) throws IOException {
        Optional<StudyPackage> packed = packager.pack(studyInstanceUid);
        if (packed.isEmpty()) {
            log.info("Study {} has no instances waiting, nothing to archive", studyInstanceUid);
            return;
        }
        StudyPackage study = packed.get();
        try {
            log.info("Uploading {} ({} KB) to the DMS", study.metadata(), study.zipSize() / 1024);
            String documentId = dms.archive(study);
            // Only now, with the document confirmed by the DMS (201 Created), may the received files go.
            store.deleteArchived(studyInstanceUid, study.instanceFiles());
            log.info("Archived study {} as DMS document {} ({} instances)",
                    studyInstanceUid, documentId, study.metadata().instanceCount());
        } finally {
            Files.deleteIfExists(study.zipFile()); // rebuilt from the instance files if the study is tried again
        }
    }
}
