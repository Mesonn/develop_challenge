package io.github.mesonn.dicomgateway.ingest;

/** Answer of the ingest endpoint. */
public record IngestResult(String studyInstanceUid, String sopInstanceUid, Outcome outcome) {

    public enum Outcome {
        /** New instance, waits in incoming/ until its study is archived. */
        STORED,
        /** Received again while still waiting: the waiting file was replaced (same image, same SOP UID). */
        REPLACED,
        /** Already in the DMS: nothing stored, nothing uploaded. */
        ALREADY_ARCHIVED
    }
}
