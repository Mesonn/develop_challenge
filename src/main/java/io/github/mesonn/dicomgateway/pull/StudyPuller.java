package io.github.mesonn.dicomgateway.pull;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.mesonn.dicomgateway.config.PullProperties;
import io.github.mesonn.dicomgateway.registry.ArchiveRegistry;
import io.github.mesonn.dicomgateway.settings.GatewaySettingsStore;
import io.github.mesonn.dicomgateway.study.StudyCompletionTracker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Part B, Pull: every {@code gateway.pull.interval} it checks the PACS (C-ECHO), looks for studies (C-FIND) and has
 * the ones the DMS does not have yet sent to our own AE title (C-MOVE). From there they take exactly the Part A path:
 * BridgeLink listener, ingest, quiet period, DMS. Push and pull share the archive registry, so a study is archived
 * once, however it arrived.
 *
 * Nothing is deleted or written here, so a failed round loses nothing: the next round simply asks again.
 * The settings are read from the {@link GatewaySettingsStore} at every tick, so changes from the UI apply at once.
 */
@Component
public class StudyPuller {

    private static final Logger log = LoggerFactory.getLogger(StudyPuller.class);

    enum Decision { MOVE, ALREADY_ARCHIVED, IN_PROGRESS }

    private final PacsClient pacs;
    private final ArchiveRegistry registry;
    private final StudyCompletionTracker tracker;
    private final Clock clock;
    private final GatewaySettingsStore store;
    private final AtomicBoolean pullRequested = new AtomicBoolean();
    private volatile PullRound lastRound;

    public StudyPuller(PacsClient pacs, ArchiveRegistry registry, StudyCompletionTracker tracker, Clock clock,
                       GatewaySettingsStore store) {
        this.pacs = pacs;
        this.registry = registry;
        this.tracker = tracker;
        this.clock = clock;
        this.store = store;
        PullProperties settings = store.current().pull();
        if (settings.enabled()) {
            log.info("Pull enabled: {} every {}, study dates {} to {}, modalities {}", settings.pacs(),
                    settings.interval(), orOpen(settings.studyDateFrom()), orOpen(settings.studyDateTo()),
                    settings.modalities().isEmpty() ? "all" : settings.modalities());
        }
    }

    /** "Pull now" from the UI: the next tick (within 5 s) starts a round, even if the pull is switched off. */
    public void pullSoon() {
        pullRequested.set(true);
    }

    /** The last round, or null before the first one. */
    public PullRound lastRound() {
        return lastRound;
    }

    /**
     * Wakes up every 5 s and starts a round when one is due (like {@code while True: sleep(5); if due: pull()}).
     * Checking instead of a fixed schedule means a changed interval or "enabled" applies without a restart.
     */
    @Scheduled(fixedDelay = 5, timeUnit = TimeUnit.SECONDS)
    public void pullWhenDue() {
        PullProperties current = store.current().pull();
        Instant now = clock.instant();
        if (!pullRequested.getAndSet(false)) {
            if (!current.enabled()) {
                return;
            }
            PullRound previous = lastRound;
            if (previous != null && now.isBefore(previous.startedAt().plus(current.interval()))) {
                return;
            }
        }
        try {
            lastRound = pullOnce(current);
        } catch (RuntimeException e) { // e.g. the registry database: log once per interval, not every 5 s
            log.error("Pull round failed, trying again in {}", current.interval(), e);
            lastRound = PullRound.stoppedEarly(now, e.toString());
        }
    }

    /** One round: C-ECHO, C-FIND, then a C-MOVE for every study the DMS does not have completely. */
    PullRound pullOnce(PullProperties current) {
        Instant startedAt = clock.instant();
        List<FoundStudy> studies;
        try {
            pacs.echo(current);
            studies = pacs.findStudies(current);
        } catch (PacsException e) {
            log.warn("Pull: {}. Trying again in {}", e.getMessage(), current.interval());
            return PullRound.stoppedEarly(startedAt, e.getMessage());
        }

        Set<String> receiving = tracker.waitingStudies();
        int moved = 0, alreadyArchived = 0, inProgress = 0, failed = 0;
        for (FoundStudy study : studies) {
            switch (decide(study, receiving)) {
                case ALREADY_ARCHIVED -> alreadyArchived++;
                case IN_PROGRESS -> inProgress++;
                case MOVE -> {
                    if (move(current, study)) {
                        moved++;
                    } else {
                        failed++;
                    }
                }
            }
        }
        log.info("Pull from {}: {} studies found, {} moved, {} already archived, {} in progress, {} failed",
                current.pacs(), studies.size(), moved, alreadyArchived, inProgress, failed);
        return new PullRound(startedAt, null, studies.size(), moved, alreadyArchived, inProgress, failed);
    }

    /**
     * "Already transferred studies are not fetched again": the registry counts the instances of a study that are in
     * the DMS. If the PACS has more (late images), the study is moved again; the ingest drops the known instances
     * and only the new ones become a supplement document.
     */
    Decision decide(FoundStudy study, Set<String> receiving) {
        if (receiving.contains(study.studyInstanceUid())) {
            return Decision.IN_PROGRESS; // its images are here, waiting for the quiet period or a DMS retry
        }
        long archived = registry.archivedInstanceCount(study.studyInstanceUid());
        if (study.numberOfInstances() == null) {
            // The PACS did not report a count, so "archived at least once" is all we can know.
            return archived > 0 ? Decision.ALREADY_ARCHIVED : Decision.MOVE;
        }
        return archived >= study.numberOfInstances() ? Decision.ALREADY_ARCHIVED : Decision.MOVE;
    }

    private boolean move(PullProperties current, FoundStudy study) {
        String uid = study.studyInstanceUid();
        try {
            log.info("Pull: C-MOVE study {} ({} instances in the PACS, {} already archived) to {}", uid,
                    study.numberOfInstances() == null ? "?" : study.numberOfInstances(),
                    registry.archivedInstanceCount(uid), current.aeTitle());
            MoveResult result = pacs.move(current, uid);
            if (result.allSent()) {
                log.info("Pull: PACS sent study {} to {} ({} instances)", uid, current.aeTitle(), result.completed());
                return true;
            }
            log.warn("Pull: C-MOVE of study {} incomplete (status {}, {} sent, {} failed). Trying again next round",
                    uid, result.statusHex(), result.completed(), result.failed());
        } catch (PacsException e) {
            log.warn("Pull: C-MOVE of study {} failed: {}. Trying again next round", uid, e.getMessage());
        }
        return false;
    }

    private static Object orOpen(Object date) {
        return date == null ? "open" : date;
    }
}
