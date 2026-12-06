package io.github.mesonn.dicomgateway.ingest;

/** The received data is not a usable DICOM instance (not DICOM at all, or required UIDs missing/invalid). */
public class InvalidDicomException extends RuntimeException {

    public InvalidDicomException(String message) {
        super(message);
    }

    public InvalidDicomException(String message, Throwable cause) {
        super(message, cause);
    }
}
