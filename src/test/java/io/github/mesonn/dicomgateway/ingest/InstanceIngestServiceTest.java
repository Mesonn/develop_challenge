package io.github.mesonn.dicomgateway.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.stream.Stream;

import io.github.mesonn.dicomgateway.config.StorageProperties;
import io.github.mesonn.dicomgateway.config.StudyProperties;
import io.github.mesonn.dicomgateway.ingest.IngestResult.Outcome;
import io.github.mesonn.dicomgateway.registry.ArchiveRegistry;
import io.github.mesonn.dicomgateway.study.StudyCompletionTracker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class InstanceIngestServiceTest {

    @TempDir
    Path base;

    private StudyCompletionTracker tracker;
    private final ArchiveRegistry registry = mock(ArchiveRegistry.class); // knows nothing unless a test says so
    private InstanceIngestService service;

    @BeforeEach
    void setUp() throws IOException {
        IncomingInstanceStore store = new IncomingInstanceStore(new StorageProperties(base));
        tracker = new StudyCompletionTracker(store, new StudyProperties(Duration.ofSeconds(60), Duration.ofSeconds(5)),
                Clock.systemUTC(), studyUid -> { });
        service = new InstanceIngestService(store, new DicomMetadataReader(), tracker, registry);
    }

    @Test
    void storesInstanceInItsStudyFolderUnchanged() throws IOException {
        byte[] dicom = DicomTestFiles.toBytes(DicomTestFiles.completeCt());

        IngestResult result = service.ingest(new ByteArrayInputStream(dicom), "ORTHANC");

        Path stored = base.resolve("incoming").resolve(DicomTestFiles.STUDY_UID).resolve(DicomTestFiles.SOP_UID + ".dcm");
        assertThat(stored).exists().hasBinaryContent(dicom);
        assertThat(result.outcome()).isEqualTo(Outcome.STORED);
        assertThat(filesIn(base.resolve("tmp"))).isZero();
    }

    @Test
    void storedInstanceStartsTheQuietPeriodOfItsStudy() throws IOException {
        service.ingest(new ByteArrayInputStream(DicomTestFiles.toBytes(DicomTestFiles.completeCt())), "ORTHANC");

        assertThat(tracker.waitingStudies()).containsExactly(DicomTestFiles.STUDY_UID);
    }

    @Test
    void sameInstanceTwiceIsStoredOnceAndReportedAsRedelivery() throws IOException {
        byte[] dicom = DicomTestFiles.toBytes(DicomTestFiles.completeCt());

        service.ingest(new ByteArrayInputStream(dicom), "ORTHANC");
        IngestResult second = service.ingest(new ByteArrayInputStream(dicom), "ORTHANC");

        assertThat(second.outcome()).isEqualTo(Outcome.REPLACED);
        assertThat(filesIn(base.resolve("incoming").resolve(DicomTestFiles.STUDY_UID))).isEqualTo(1);
    }

    @Test
    void instanceAlreadyInTheDmsIsAcknowledgedButNotStored() throws IOException {
        when(registry.isArchived(DicomTestFiles.SOP_UID)).thenReturn(true);

        IngestResult result = service.ingest(
                new ByteArrayInputStream(DicomTestFiles.toBytes(DicomTestFiles.completeCt())), "ORTHANC");

        assertThat(result.outcome()).isEqualTo(Outcome.ALREADY_ARCHIVED);
        assertThat(filesIn(base.resolve("incoming"))).isZero();
        assertThat(filesIn(base.resolve("tmp"))).isZero();
        assertThat(tracker.waitingStudies()).isEmpty(); // nothing to upload
    }

    @Test
    void invalidDataIsKeptInRejectedAndNotInIncoming() throws IOException {
        assertThatThrownBy(() -> service.ingest(new ByteArrayInputStream("undefined".getBytes()), "ORTHANC"))
                .isInstanceOf(InvalidDicomException.class);

        assertThat(filesIn(base.resolve("rejected"))).isEqualTo(1);
        assertThat(filesIn(base.resolve("incoming"))).isZero();
        assertThat(tracker.waitingStudies()).isEmpty();
        assertThat(filesIn(base.resolve("tmp"))).isZero();
    }

    @Test
    void leftoverPartFilesFromACrashAreDeletedAtStartup() throws IOException {
        Path leftover = Files.writeString(base.resolve("tmp").resolve("crashed.part"), "half a file");

        new IncomingInstanceStore(new StorageProperties(base));

        assertThat(leftover).doesNotExist();
    }

    private static long filesIn(Path dir) throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            return files.count();
        }
    }
}
