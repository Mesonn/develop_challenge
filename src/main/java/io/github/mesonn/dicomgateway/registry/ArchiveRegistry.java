package io.github.mesonn.dicomgateway.registry;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Remembers which instances are already in the DMS (H2 database file in the data folder, survives restarts).
 * This is what keeps a re-delivery from ending up in the DMS twice.
 *
 * Written only after the DMS confirmed the upload (201), and before the local files are deleted.
 */
@Component
public class ArchiveRegistry {

    private final ArchivedInstanceRepository repository;
    private final Clock clock;

    ArchiveRegistry(ArchivedInstanceRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    public boolean isArchived(String sopInstanceUid) {
        return repository.existsById(sopInstanceUid);
    }

    /** The study's documents in the DMS: empty = never archived; more than one = the study got supplements. */
    public List<String> documentIds(String studyInstanceUid) {
        return repository.documentIds(studyInstanceUid);
    }

    public long archivedInstanceCount(String studyInstanceUid) {
        return repository.countByStudyInstanceUid(studyInstanceUid);
    }

    /** All rows in one transaction: either every instance of the document is recorded, or none. */
    @Transactional
    public void recordArchived(String studyInstanceUid, List<String> sopInstanceUids, String documentId) {
        Instant now = clock.instant();
        repository.saveAll(sopInstanceUids.stream()
                .map(sop -> new ArchivedInstance(sop, studyInstanceUid, documentId, now))
                .toList());
    }
}
