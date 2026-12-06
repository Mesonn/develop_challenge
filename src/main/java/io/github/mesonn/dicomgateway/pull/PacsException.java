package io.github.mesonn.dicomgateway.pull;

/** A DICOM operation with the PACS failed (not reachable, association rejected, error status). Retried next round. */
public class PacsException extends RuntimeException {

    public PacsException(String message) {
        super(message);
    }

    public PacsException(String message, Throwable cause) {
        super(message, cause);
    }
}
