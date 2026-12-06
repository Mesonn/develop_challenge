package io.github.mesonn.dicomgateway.pull;

import java.time.Instant;

/**
 * What one pull round did (logged, and shown in the UI later).
 *
 * @param startedAt       when the round started
 * @param error           why the round stopped early (PACS not reachable, query failed), or null
 * @param found           studies the C-FIND returned
 * @param moved           studies the PACS sent to us completely
 * @param alreadyArchived studies skipped because the DMS already has all their instances
 * @param inProgress      studies skipped because they are still being received or archived
 * @param failed          studies whose C-MOVE failed (tried again next round)
 */
public record PullRound(Instant startedAt, String error, int found, int moved, int alreadyArchived, int inProgress,
                        int failed) {

    static PullRound stoppedEarly(Instant startedAt, String error) {
        return new PullRound(startedAt, error, 0, 0, 0, 0, 0);
    }
}
