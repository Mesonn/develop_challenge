package io.github.mesonn.dicomgateway.pull;

import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.dcm4che3.net.Status;

/**
 * The final C-MOVE response. The PACS sends the images in sub-operations (one C-STORE per image to the move
 * destination) and reports how many of them worked.
 *
 * @param status    0000 = all sent, B000 = some failed, Axxx/Cxxx = the move failed
 * @param completed images sent
 * @param failed    images the PACS could not send
 * @param warning   images sent with a warning
 */
public record MoveResult(int status, int completed, int failed, int warning) {

    static MoveResult of(Attributes finalResponse) {
        return new MoveResult(
                finalResponse.getInt(Tag.Status, -1),
                finalResponse.getInt(Tag.NumberOfCompletedSuboperations, 0),
                finalResponse.getInt(Tag.NumberOfFailedSuboperations, 0),
                finalResponse.getInt(Tag.NumberOfWarningSuboperations, 0));
    }

    /** Every image of the study reached the move destination. */
    public boolean allSent() {
        return status == Status.Success && failed == 0;
    }

    public String statusHex() {
        return String.format("%04X", status & 0xFFFF);
    }
}
