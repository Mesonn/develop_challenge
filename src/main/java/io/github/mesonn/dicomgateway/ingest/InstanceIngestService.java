package io.github.mesonn.dicomgateway.ingest;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import io.github.mesonn.dicomgateway.ingest.IngestResult.Outcome;
import io.github.mesonn.dicomgateway.registry.ArchiveRegistry;
import io.github.mesonn.dicomgateway.study.StudyCompletionTracker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Entry point for every received instance. Push (PACS sends) and Pull (we C-MOVE) both end here,
 * because BridgeLink forwards both the same way.
 *
 * Order matters for "no data loss": 1. bytes on disk, 2. read the header, 3. atomic move into the study folder.
 * Only then does the caller answer with success. If anything fails before, the sender keeps the data and retries.
 * An instance that is already in the DMS is answered with success but not stored: re-deliveries never reach the DMS.
 */
@Service
public class InstanceIngestService {

    private static final Logger log = LoggerFactory.getLogger(InstanceIngestService.class);

    private final IncomingInstanceStore store;
    private final DicomMetadataReader reader;
    private final StudyCompletionTracker tracker;
    private final ArchiveRegistry registry;

    public InstanceIngestService(IncomingInstanceStore store, DicomMetadataReader reader, StudyCompletionTracker tracker,
                                 ArchiveRegistry registry) {
        this.store = store;
        this.reader = reader;
        this.tracker = tracker;
        this.registry = registry;
    }

    public IngestResult ingest(InputStream body, String callingAet) throws IOException {
        Path received = store.receive(body);

        InstanceMetadata metadata;
        try {
            metadata = reader.read(received);
        } catch (InvalidDicomException e) {
            Path kept = store.reject(received);
            log.warn("Rejected data from {}: {} (kept as rejected/{})", callingAet, e.getMessage(), kept.getFileName());
            throw e;
        }

        if (registry.isArchived(metadata.sopInstanceUid())) {
            // Same SOP Instance UID = same image. Success, so the sender does not retry; nothing to store or upload.
            Files.deleteIfExists(received);
            log.info("Skipped {} from {}: already in the DMS", metadata, callingAet);
            return new IngestResult(metadata.studyInstanceUid(), metadata.sopInstanceUid(), Outcome.ALREADY_ARCHIVED);
        }

        boolean redelivery;
        try {
            redelivery = store.accept(received, metadata);
        } catch (IOException e) {
            Files.deleteIfExists(received); // not acknowledged, so the sender retries
            throw e;
        }

        // Only after the file is in incoming/: (re)start the quiet period of its study.
        tracker.instanceStored(metadata.studyInstanceUid());

        log.info("Received {} from {}{}", metadata, callingAet, redelivery ? " (re-delivery, replaced)" : "");
        return new IngestResult(metadata.studyInstanceUid(), metadata.sopInstanceUid(),
                redelivery ? Outcome.REPLACED : Outcome.STORED);
    }
}
