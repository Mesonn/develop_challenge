package io.github.mesonn.dicomgateway.ingest;

import java.io.IOException;
import java.io.InputStream;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Receives single DICOM instances from the BridgeLink channel (HTTP POST, body = the DICOM file).
 *
 * Status codes tell BridgeLink what to do: 200 = stored, done. 400 = not usable DICOM (kept in rejected/).
 * 5xx (e.g. disk full) = not stored; BridgeLink keeps the message in its queue and retries.
 */
@RestController
public class InstanceIngestController {

    static final String CALLING_AET_HEADER = "X-Calling-AET";

    private final InstanceIngestService service;

    public InstanceIngestController(InstanceIngestService service) {
        this.service = service;
    }

    /** {@code InputStream} = the raw request body, streamed to disk without loading it into memory. */
    @PostMapping(path = "/api/instances", consumes = "application/dicom", produces = MediaType.APPLICATION_JSON_VALUE)
    public IngestResult receive(InputStream body,
                                @RequestHeader(name = CALLING_AET_HEADER, required = false) String callingAet) throws IOException {
        return service.ingest(body, callingAet == null || callingAet.isBlank() ? "unknown AE" : callingAet);
    }

    @ExceptionHandler(InvalidDicomException.class)
    ProblemDetail invalidDicom(InvalidDicomException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }
}
