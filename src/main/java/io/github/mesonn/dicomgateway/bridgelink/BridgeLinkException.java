package io.github.mesonn.dicomgateway.bridgelink;

/** A deploy step failed. The message names the step and, where possible, what to check. */
public class BridgeLinkException extends RuntimeException {

    public BridgeLinkException(String message) {
        super(message);
    }

    public BridgeLinkException(String message, Throwable cause) {
        super(message, cause);
    }
}
