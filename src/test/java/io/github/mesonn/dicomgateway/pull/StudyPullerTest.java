package io.github.mesonn.dicomgateway.pull;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import io.github.mesonn.dicomgateway.config.ChannelProperties;
import io.github.mesonn.dicomgateway.config.PullProperties;
import io.github.mesonn.dicomgateway.registry.ArchiveRegistry;
import io.github.mesonn.dicomgateway.settings.GatewaySettings;
import io.github.mesonn.dicomgateway.settings.GatewaySettingsStore;
import io.github.mesonn.dicomgateway.study.StudyCompletionTracker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class StudyPullerTest {

    static final PullProperties ENABLED = settings(true);
    static final MoveResult ALL_SENT = new MoveResult(0x0000, 3, 0, 0);

    PacsClient pacs = mock(PacsClient.class);
    ArchiveRegistry registry = mock(ArchiveRegistry.class);
    StudyCompletionTracker tracker = mock(StudyCompletionTracker.class);
    Clock clock = mock(Clock.class);
    Instant now = Instant.parse("2026-01-01T10:00:00Z");

    @BeforeEach
    void setUp() {
        when(clock.instant()).thenAnswer(invocation -> now);
        when(tracker.waitingStudies()).thenReturn(Set.of());
        when(pacs.move(any(), anyString())).thenReturn(ALL_SENT);
    }

    static final ChannelProperties CHANNEL = new ChannelProperties("DMSGATEWAY", 11112, List.of("ORTHANC"),
            "http://host.docker.internal:8080/api/instances");

    StudyPuller puller(PullProperties settings) {
        GatewaySettingsStore store = mock(GatewaySettingsStore.class);
        when(store.current()).thenReturn(new GatewaySettings(CHANNEL, settings));
        return new StudyPuller(pacs, registry, tracker, clock, store);
    }

    static PullProperties settings(boolean enabled) {
        return new PullProperties(enabled, Duration.ofMinutes(5), new PullProperties.Pacs("ORTHANC", "localhost", 4242),
                "DMSGATEWAY", LocalDate.of(2000, 1, 1), null, List.of());
    }

    static FoundStudy study(String uid, Integer instances) {
        return new FoundStudy(uid, "20000101", List.of("CT"), instances);
    }

    @Test
    void studiesTheDmsAlreadyHasCompletelyAreNotFetchedAgain() {
        when(pacs.findStudies(ENABLED)).thenReturn(List.of(study("1.1", 133), study("1.2", 3)));
        when(registry.archivedInstanceCount("1.1")).thenReturn(133L);
        when(registry.archivedInstanceCount("1.2")).thenReturn(0L);

        PullRound round = puller(ENABLED).pullOnce(ENABLED);

        verify(pacs, never()).move(any(), eq("1.1"));
        verify(pacs).move(ENABLED, "1.2");
        assertThat(round).isEqualTo(new PullRound(now, null, 2, 1, 1, 0, 0));
    }

    @Test
    void studyWithLateInstancesInThePacsIsFetchedAgain() {
        when(pacs.findStudies(ENABLED)).thenReturn(List.of(study("1.1", 133)));
        when(registry.archivedInstanceCount("1.1")).thenReturn(100L);

        puller(ENABLED).pullOnce(ENABLED);

        verify(pacs).move(ENABLED, "1.1"); // the ingest drops the 100 known instances, the 33 new ones are archived
    }

    @Test
    void studyStillBeingReceivedIsNotFetchedAgain() {
        when(pacs.findStudies(ENABLED)).thenReturn(List.of(study("1.1", 133)));
        when(tracker.waitingStudies()).thenReturn(Set.of("1.1"));

        PullRound round = puller(ENABLED).pullOnce(ENABLED);

        verify(pacs, never()).move(any(), anyString());
        assertThat(round.inProgress()).isEqualTo(1);
    }

    @Test
    void withoutAnInstanceCountFromThePacsAStudyIsFetchedOnlyIfNothingOfItIsArchived() {
        when(pacs.findStudies(ENABLED)).thenReturn(List.of(study("1.1", null), study("1.2", null)));
        when(registry.archivedInstanceCount("1.1")).thenReturn(1L);
        when(registry.archivedInstanceCount("1.2")).thenReturn(0L);

        puller(ENABLED).pullOnce(ENABLED);

        verify(pacs, never()).move(any(), eq("1.1"));
        verify(pacs).move(ENABLED, "1.2");
    }

    @Test
    void unreachablePacsStopsTheRoundBeforeAnyQuery() {
        doThrow(new PacsException("No association with ORTHANC@localhost:4242")).when(pacs).echo(ENABLED);

        PullRound round = puller(ENABLED).pullOnce(ENABLED);

        verify(pacs, never()).findStudies(any());
        assertThat(round.error()).contains("No association");
    }

    @Test
    void oneFailedMoveDoesNotStopTheOthers() {
        when(pacs.findStudies(ENABLED)).thenReturn(List.of(study("1.1", 3), study("1.2", 3), study("1.3", 3)));
        when(pacs.move(ENABLED, "1.1")).thenThrow(new PacsException("C-MOVE failed"));
        when(pacs.move(ENABLED, "1.2")).thenReturn(new MoveResult(0xB000, 2, 1, 0)); // one image failed

        PullRound round = puller(ENABLED).pullOnce(ENABLED);

        verify(pacs).move(ENABLED, "1.3");
        assertThat(round.moved()).isEqualTo(1);
        assertThat(round.failed()).isEqualTo(2);
    }

    @Test
    void pullsOnlyWhenEnabled() {
        puller(settings(false)).pullWhenDue();

        verify(pacs, never()).echo(any());
    }

    @Test
    void pullsAtOnceAndThenOncePerInterval() {
        StudyPuller puller = puller(ENABLED);

        puller.pullWhenDue();                 // first round right away
        now = now.plus(Duration.ofMinutes(4));
        puller.pullWhenDue();                 // not due yet
        now = now.plus(Duration.ofMinutes(1));
        puller.pullWhenDue();                 // 5 minutes after the first round

        verify(pacs, times(2)).echo(ENABLED);
    }

    @Test
    void pullNowStartsOneRoundEvenWhenSwitchedOffOrNotDue() {
        PullProperties off = settings(false);
        StudyPuller puller = puller(off);

        puller.pullSoon();
        puller.pullWhenDue();   // runs although switched off
        puller.pullWhenDue();   // only once

        verify(pacs, times(1)).echo(off);
    }
}
