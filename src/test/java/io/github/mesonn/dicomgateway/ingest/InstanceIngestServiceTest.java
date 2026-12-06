package io.github.mesonn.dicomgateway.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import io.github.mesonn.dicomgateway.config.StorageProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class InstanceIngestServiceTest {

    @TempDir
    Path base;

    private InstanceIngestService service;

    @BeforeEach
    void setUp() {
        service = new InstanceIngestService(new IncomingInstanceStore(new StorageProperties(base)), new DicomMetadataReader());
    }

    @Test
    void storesInstanceInItsStudyFolderUnchanged() throws IOException {
        byte[] dicom = DicomTestFiles.toBytes(DicomTestFiles.completeCt());

        IngestResult result = service.ingest(new ByteArrayInputStream(dicom), "ORTHANC");

        Path stored = base.resolve("incoming").resolve(DicomTestFiles.STUDY_UID).resolve(DicomTestFiles.SOP_UID + ".dcm");
        assertThat(stored).exists().hasBinaryContent(dicom);
        assertThat(result.redelivery()).isFalse();
        assertThat(filesIn(base.resolve("tmp"))).isZero();
    }

    @Test
    void sameInstanceTwiceIsStoredOnceAndReportedAsRedelivery() throws IOException {
        byte[] dicom = DicomTestFiles.toBytes(DicomTestFiles.completeCt());

        service.ingest(new ByteArrayInputStream(dicom), "ORTHANC");
        IngestResult second = service.ingest(new ByteArrayInputStream(dicom), "ORTHANC");

        assertThat(second.redelivery()).isTrue();
        assertThat(filesIn(base.resolve("incoming").resolve(DicomTestFiles.STUDY_UID))).isEqualTo(1);
    }

    @Test
    void invalidDataIsKeptInRejectedAndNotInIncoming() throws IOException {
        assertThatThrownBy(() -> service.ingest(new ByteArrayInputStream("undefined".getBytes()), "ORTHANC"))
                .isInstanceOf(InvalidDicomException.class);

        assertThat(filesIn(base.resolve("rejected"))).isEqualTo(1);
        assertThat(filesIn(base.resolve("incoming"))).isZero();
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
