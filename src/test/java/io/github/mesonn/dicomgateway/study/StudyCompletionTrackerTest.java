package io.github.mesonn.dicomgateway.study;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import io.github.mesonn.dicomgateway.config.StorageProperties;
import io.github.mesonn.dicomgateway.config.StudyProperties;
import io.github.mesonn.dicomgateway.ingest.IncomingInstanceStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StudyCompletionTrackerTest {

    private static final String STUDY_A = "1.2.3.1";
    private static final String STUDY_B = "1.2.3.2";
    private static final Duration QUIET = Duration.ofSeconds(60);

    @TempDir
    Path base;

    private final TestClock clock = new TestClock();
    private final List<String> handedOver = new ArrayList<>();
    private IncomingInstanceStore store;
    private boolean failNextHandOver;

    @BeforeEach
    void setUp() {
        store = new IncomingInstanceStore(new StorageProperties(base));
    }

    private StudyCompletionTracker newTracker() throws IOException {
        return new StudyCompletionTracker(store, new StudyProperties(QUIET, Duration.ofSeconds(5)), clock, studyUid -> {
            handedOver.add(studyUid);
            if (failNextHandOver) {
                failNextHandOver = false;
                throw new IOException("DMS not reachable");
            }
        });
    }

    @Test
    void studyIsHandedOverOnceWhenTheQuietPeriodIsOver() throws IOException {
        StudyCompletionTracker tracker = newTracker();
        tracker.instanceStored(STUDY_A);

        clock.advance(Duration.ofSeconds(59));
        tracker.handOverCompleteStudies();
        assertThat(handedOver).isEmpty();

        clock.advance(Duration.ofSeconds(1));
        tracker.handOverCompleteStudies();
        clock.advance(QUIET);
        tracker.handOverCompleteStudies();
        assertThat(handedOver).containsExactly(STUDY_A);
        assertThat(tracker.waitingStudies()).isEmpty();
    }

    @Test
    void eachNewInstanceRestartsTheQuietPeriod() throws IOException {
        StudyCompletionTracker tracker = newTracker();
        tracker.instanceStored(STUDY_A);
        clock.advance(Duration.ofSeconds(50));
        tracker.instanceStored(STUDY_A);

        clock.advance(Duration.ofSeconds(50));
        tracker.handOverCompleteStudies();
        assertThat(handedOver).isEmpty();

        clock.advance(Duration.ofSeconds(10));
        tracker.handOverCompleteStudies();
        assertThat(handedOver).containsExactly(STUDY_A);
    }

    @Test
    void studiesAreTimedIndependently() throws IOException {
        StudyCompletionTracker tracker = newTracker();
        tracker.instanceStored(STUDY_A);
        clock.advance(Duration.ofSeconds(30));
        tracker.instanceStored(STUDY_B);

        clock.advance(Duration.ofSeconds(30));
        tracker.handOverCompleteStudies();

        assertThat(handedOver).containsExactly(STUDY_A);
        assertThat(tracker.waitingStudies()).containsExactly(STUDY_B);
    }

    @Test
    void failedHandOverIsRetriedAfterAnotherQuietPeriod() throws IOException {
        StudyCompletionTracker tracker = newTracker();
        tracker.instanceStored(STUDY_A);
        failNextHandOver = true;

        clock.advance(QUIET);
        tracker.handOverCompleteStudies();
        assertThat(handedOver).hasSize(1);
        assertThat(tracker.waitingStudies()).containsExactly(STUDY_A);

        clock.advance(Duration.ofSeconds(59));
        tracker.handOverCompleteStudies();
        assertThat(handedOver).hasSize(1);

        clock.advance(Duration.ofSeconds(1));
        tracker.handOverCompleteStudies();
        assertThat(handedOver).containsExactly(STUDY_A, STUDY_A);
        assertThat(tracker.waitingStudies()).isEmpty();
    }

    @Test
    void instanceArrivingAfterTheHandOverStartsANewRound() throws IOException {
        StudyCompletionTracker tracker = newTracker();
        tracker.instanceStored(STUDY_A);
        clock.advance(QUIET);
        tracker.handOverCompleteStudies();

        tracker.instanceStored(STUDY_A); // a late instance
        clock.advance(QUIET);
        tracker.handOverCompleteStudies();

        assertThat(handedOver).containsExactly(STUDY_A, STUDY_A);
    }

    @Test
    void studiesStillOnDiskAreResumedAfterARestart() throws IOException {
        Files.createDirectories(store.incomingDirectory().resolve(STUDY_A));

        StudyCompletionTracker tracker = newTracker();
        assertThat(tracker.waitingStudies()).containsExactly(STUDY_A);

        tracker.handOverCompleteStudies();
        assertThat(handedOver).as("waits a full quiet period after the restart").isEmpty();

        clock.advance(QUIET);
        tracker.handOverCompleteStudies();
        assertThat(handedOver).containsExactly(STUDY_A);
    }
}
