package io.github.mesonn.dicomgateway.study;

import java.io.IOException;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** What happens to a complete study: pack it, then (step 7) upload it to the DMS. */
@Component
public class StudyArchiver implements CompletedStudyHandler {

    private static final Logger log = LoggerFactory.getLogger(StudyArchiver.class);

    private final StudyPackager packager;

    public StudyArchiver(StudyPackager packager) {
        this.packager = packager;
    }

    @Override
    public void studyComplete(String studyInstanceUid) throws IOException {
        Optional<StudyPackage> packed = packager.pack(studyInstanceUid);
        if (packed.isEmpty()) {
            log.info("Study {} has no instances waiting, nothing to archive", studyInstanceUid);
            return;
        }
        StudyPackage study = packed.get();
        log.info("Study complete: {} packed into {} ({} KB)",
                study.metadata(), study.zipFile().getFileName(), study.zipSize() / 1024);
        // Step 7: upload the package to the DMS. Only after the DMS confirmed it, delete exactly
        // study.instanceFiles() (not the whole folder: a late instance may have arrived meanwhile).
    }
}
