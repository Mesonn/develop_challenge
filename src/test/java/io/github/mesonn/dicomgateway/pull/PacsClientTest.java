package io.github.mesonn.dicomgateway.pull;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;

import io.github.mesonn.dicomgateway.config.PullProperties;
import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.dcm4che3.net.Status;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Our SCU against a real (fake) PACS over TCP: checks what actually goes over the wire. */
class PacsClientTest {

    static FakePacs pacs;
    static PacsClient client;

    @BeforeAll
    static void start() throws Exception {
        pacs = new FakePacs("TESTPACS");
        client = new PacsClient();
    }

    @AfterAll
    static void stop() {
        client.close();
        pacs.close();
    }

    @BeforeEach
    void reset() {
        pacs.finds.clear();
        pacs.moves.clear();
        pacs.matches = List.of();
    }

    static PullProperties settings(String pacsAeTitle, int port, List<String> modalities) {
        return new PullProperties(true, Duration.ofMinutes(5), new PullProperties.Pacs(pacsAeTitle, "127.0.0.1", port),
                "DMSGATEWAY", LocalDate.of(2000, 1, 1), null, modalities);
    }

    PullProperties settings() {
        return settings("TESTPACS", pacs.port, List.of());
    }

    @Test
    void echoSucceedsWhenThePacsAcceptsUs() {
        client.echo(settings());
    }

    @Test
    void wrongPacsAeTitleIsReportedAsRejectedAssociation() {
        assertThatThrownBy(() -> client.echo(settings("OTHERPACS", pacs.port, List.of())))
                .isInstanceOf(PacsException.class)
                .hasMessageContaining("No association with OTHERPACS@127.0.0.1:" + pacs.port);
    }

    @Test
    void unreachablePacsIsReported() throws Exception {
        int nothingListening;
        try (var socket = new java.net.ServerSocket(0)) {
            nothingListening = socket.getLocalPort();
        }
        assertThatThrownBy(() -> client.echo(settings("TESTPACS", nothingListening, List.of())))
                .isInstanceOf(PacsException.class)
                .hasMessageContaining("No association");
    }

    @Test
    void findAsksForStudiesInTheDateRangeAtStudyLevel() {
        pacs.matches = List.of(FakePacs.match("1.2.3", "CT\\SR", 133));

        List<FoundStudy> studies = client.findStudies(settings());

        assertThat(studies).containsExactly(new FoundStudy("1.2.3", "20000101", List.of("CT", "SR"), 133));
        FakePacs.Request request = pacs.finds.get(0);
        assertThat(request.callingAet()).isEqualTo("DMSGATEWAY");
        Attributes keys = request.keys();
        assertThat(keys.getString(Tag.QueryRetrieveLevel)).isEqualTo("STUDY");
        assertThat(keys.getString(Tag.StudyDate)).isEqualTo("20000101-");
        // Return keys travel as empty attributes: "send me this value"
        assertThat(keys.contains(Tag.StudyInstanceUID)).isTrue();
        assertThat(keys.contains(Tag.NumberOfStudyRelatedInstances)).isTrue();
        assertThat(keys.containsValue(Tag.ModalitiesInStudy)).isFalse();
        // No patient data asked for, so none can end up in our logs
        assertThat(keys.contains(Tag.PatientName)).isFalse();
    }

    @Test
    void oneQueryPerModalityAndEveryStudyOnlyOnce() {
        pacs.matches = List.of(FakePacs.match("1.2.3", "CT\\SR", 133));

        List<FoundStudy> studies = client.findStudies(settings("TESTPACS", pacs.port, List.of("CT", "SR")));

        assertThat(pacs.finds).extracting(request -> request.keys().getString(Tag.ModalitiesInStudy))
                .containsExactly("CT", "SR");
        assertThat(studies).hasSize(1);
    }

    @Test
    void moveAsksThePacsToSendTheStudyToOurOwnAeTitle() {
        pacs.moveCompleted = 133;

        MoveResult result = client.move(settings(), "1.2.3");

        FakePacs.Request request = pacs.moves.get(0);
        assertThat(request.command().getString(Tag.MoveDestination)).isEqualTo("DMSGATEWAY");
        assertThat(request.keys().getString(Tag.QueryRetrieveLevel)).isEqualTo("STUDY");
        assertThat(request.keys().getString(Tag.StudyInstanceUID)).isEqualTo("1.2.3");
        assertThat(result).isEqualTo(new MoveResult(Status.Success, 133, 0, 0));
        assertThat(result.allSent()).isTrue();
    }

    @Test
    void moveWithFailedImagesIsNotComplete() {
        pacs.moveStatus = Status.OneOrMoreFailures;
        pacs.moveCompleted = 130;
        pacs.moveFailed = 3;
        try {
            MoveResult result = client.move(settings(), "1.2.3");

            assertThat(result.allSent()).isFalse();
            assertThat(result.statusHex()).isEqualTo("B000");
        } finally {
            pacs.moveStatus = Status.Success;
            pacs.moveFailed = 0;
        }
    }

    @Test
    void studyDateRangeInDicomSyntax() {
        LocalDate from = LocalDate.of(2000, 1, 1);
        LocalDate to = LocalDate.of(2000, 12, 31);
        assertThat(PacsClient.studyDateRange(from, to)).isEqualTo("20000101-20001231");
        assertThat(PacsClient.studyDateRange(from, null)).isEqualTo("20000101-");
        assertThat(PacsClient.studyDateRange(null, to)).isEqualTo("-20001231");
        assertThat(PacsClient.studyDateRange(null, null)).isNull();
    }
}
