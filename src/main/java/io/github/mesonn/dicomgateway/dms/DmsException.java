package io.github.mesonn.dicomgateway.dms;

/** The DMS answered with an error status. The files stay in incoming/ and the study is tried again later. */
public class DmsException extends RuntimeException {

    private final int status;

    public DmsException(int status, String message) {
        super(message);
        this.status = status;
    }

    public int status() {
        return status;
    }
}
