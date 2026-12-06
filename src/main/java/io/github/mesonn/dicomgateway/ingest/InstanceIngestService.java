package io.github.mesonn.dicomgateway.ingest;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Entry point for every received instance. Push (PACS sends) and Pull (we C-MOVE) both end here,
 * because BridgeLink forwards both the same way.
 *
 * Order matters for "no data loss": 1. bytes on disk, 2. read the header, 3. atomic move into the study folder.
 * Only then does the caller answer with success. If anything fails before, the sender keeps the data and retries.
 */
@Service
public class InstanceIngestService {

    private static final Logger log = LoggerFactory.getLogger(InstanceIngestService.class);

    private final IncomingInstanceStore store;
    private final DicomMetadataReader reader;

    public InstanceIngestService(IncomingInstanceStore store, DicomMetadataReader reader) {
        this.store = store;
        this.reader = reader;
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

        boolean redelivery;
        try {
            redelivery = store.accept(received, metadata);
        } catch (IOException e) {
            Files.deleteIfExists(received); // not acknowledged, so the sender retries
            throw e;
        }

        log.info("Received {} from {}{}", metadata, callingAet, redelivery ? " (re-delivery, replaced)" : "");
        return new IngestResult(metadata.studyInstanceUid(), metadata.sopInstanceUid(), redelivery);
    }
}
