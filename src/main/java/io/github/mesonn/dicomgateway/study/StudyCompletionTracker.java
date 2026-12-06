package io.github.mesonn.dicomgateway.study;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import io.github.mesonn.dicomgateway.config.StudyProperties;
import io.github.mesonn.dicomgateway.ingest.IncomingInstanceStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Decides when a study is complete: no new instance for {@code gateway.study.quiet-period}.
 *
 * The map only holds a timer per study. The data itself is in {@code incoming/} on disk, which is why the map
 * can be rebuilt from the study folders after a restart and nothing is lost if the process dies.
 */
@Component
public class StudyCompletionTracker {

    private static final Logger log = LoggerFactory.getLogger(StudyCompletionTracker.class);

    /** Study Instance UID -> time the last instance of that study was stored. */
    private final Map<String, Instant> lastInstanceAt = new ConcurrentHashMap<>();
    private final Duration quietPeriod;
    private final Clock clock;
    private final CompletedStudyHandler handler;

    public StudyCompletionTracker(IncomingInstanceStore store, StudyProperties properties, Clock clock,
                                  CompletedStudyHandler handler) throws IOException {
        this.quietPeriod = properties.quietPeriod();
        this.clock = clock;
        this.handler = handler;

        // After a restart every study folder still on disk is not archived yet. Its quiet period starts now, so
        // instances that BridgeLink still holds in its queue can arrive before the study is packed.
        List<String> waiting = store.studiesWaiting();
        waiting.forEach(this::instanceStored);
        if (!waiting.isEmpty()) {
            log.info("Resuming {} studies found in {}", waiting.size(), store.incomingDirectory());
        }
    }

    /** Called after an instance is safely stored: (re)starts the quiet period of its study. */
    public void instanceStored(String studyInstanceUid) {
        lastInstanceAt.put(studyInstanceUid, clock.instant());
    }

    /** Studies still receiving or waiting for their quiet period to end. */
    public Set<String> waitingStudies() {
        return Set.copyOf(lastInstanceAt.keySet());
    }

    /** Runs every {@code gateway.study.check-interval} on Spring's scheduler thread, so studies are handled one after the other. */
    @Scheduled(fixedDelayString = "${gateway.study.check-interval:5s}")
    public void handOverCompleteStudies() {
        Instant now = clock.instant();
        for (Map.Entry<String, Instant> entry : lastInstanceAt.entrySet()) {
            String studyInstanceUid = entry.getKey();
            Instant lastInstance = entry.getValue();
            if (now.isBefore(lastInstance.plus(quietPeriod))) {
                continue; // still receiving
            }
            // Remove only if no new instance arrived since we read the entry (compare-and-remove).
            // An instance that arrives after this line starts a new entry and is handled in a later round.
            if (!lastInstanceAt.remove(studyInstanceUid, lastInstance)) {
                continue;
            }
            try {
                handler.studyComplete(studyInstanceUid);
            } catch (IOException | RuntimeException e) {
                // The files stay in incoming/; try again after another quiet period.
                // One line per attempt: a DMS outage must not flood the log with a stack trace every minute.
                log.error("Archiving study {} failed, retrying in {}: {}", studyInstanceUid, quietPeriod, e.toString());
                log.debug("Details of the failed attempt for study {}", studyInstanceUid, e);
                lastInstanceAt.putIfAbsent(studyInstanceUid, clock.instant());
            }
        }
    }
}
