package io.github.mesonn.dicomgateway.ingest;

/** Answer of the ingest endpoint. {@code redelivery} = this instance had already been received before. */
public record IngestResult(String studyInstanceUid, String sopInstanceUid, boolean redelivery) {
}
