package io.github.mesonn.dicomgateway.study;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.Base64;
import java.util.Collections;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import io.github.mesonn.dicomgateway.config.StorageProperties;
import io.github.mesonn.dicomgateway.ingest.DicomMetadataReader;
import io.github.mesonn.dicomgateway.ingest.DicomTestFiles;
import io.github.mesonn.dicomgateway.ingest.IncomingInstanceStore;
import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StudyPackagerTest {

    private static final String STUDY = DicomTestFiles.STUDY_UID;
    private static final String SERIES_CT = STUDY + ".1";
    private static final String SERIES_SR = STUDY + ".2";
    private static final String SOP_1 = SERIES_CT + ".1";
    private static final String SOP_2 = SERIES_CT + ".2";
    private static final String SOP_3 = SERIES_SR + ".1";

    @TempDir
    Path base;

    private StudyPackager packager;
    private Path studyDir;

    @BeforeEach
    void setUp() throws IOException {
        StorageProperties properties = new StorageProperties(base);
        IncomingInstanceStore store = new IncomingInstanceStore(properties);
        packager = new StudyPackager(store, new DicomMetadataReader(), properties);
        studyDir = Files.createDirectories(store.incomingDirectory().resolve(STUDY));
    }

    private Path addInstance(Attributes ds) {
        return DicomTestFiles.write(studyDir.resolve(ds.getString(Tag.SOPInstanceUID) + ".dcm"), ds);
    }

    @Test
    void zipContainsEveryInstanceUnchangedWithOneFolderPerSeries() throws IOException {
        Path first = addInstance(DicomTestFiles.instance(SERIES_CT, SOP_1, "CT"));
        Path second = addInstance(DicomTestFiles.instance(SERIES_CT, SOP_2, "CT"));
        Path report = addInstance(DicomTestFiles.instance(SERIES_SR, SOP_3, "SR"));

        StudyPackage study = packager.pack(STUDY).orElseThrow();

        try (ZipFile zip = new ZipFile(study.zipFile().toFile())) {
            assertThat(Collections.list(zip.entries())).extracting(ZipEntry::getName).containsExactlyInAnyOrder(
                    SERIES_CT + "/" + SOP_1 + ".dcm", SERIES_CT + "/" + SOP_2 + ".dcm", SERIES_SR + "/" + SOP_3 + ".dcm");
            assertThat(zip.getInputStream(zip.getEntry(SERIES_CT + "/" + SOP_1 + ".dcm")).readAllBytes())
                    .isEqualTo(Files.readAllBytes(first));
            assertThat(zip.getInputStream(zip.getEntry(SERIES_SR + "/" + SOP_3 + ".dcm")).readAllBytes())
                    .isEqualTo(Files.readAllBytes(report));
        }
        assertThat(study.instanceFiles()).containsExactlyInAnyOrder(first, second, report);
        assertThat(study.zipFile()).isEqualTo(base.resolve("outgoing").resolve(STUDY + ".zip"));
        assertThat(study.zipSize()).isEqualTo(Files.size(study.zipFile()));
    }

    @Test
    void archiveFieldsAreMergedFromAllInstances() throws IOException {
        // The first file (sorted by name) has no description; the field comes from the next instance that has one.
        Attributes withoutDescription = DicomTestFiles.instance(SERIES_CT, SOP_1, "CT");
        withoutDescription.remove(Tag.StudyDescription);
        addInstance(withoutDescription);
        addInstance(DicomTestFiles.instance(SERIES_CT, SOP_2, "CT"));
        addInstance(DicomTestFiles.instance(SERIES_SR, SOP_3, "SR"));

        StudyMetadata metadata = packager.pack(STUDY).orElseThrow().metadata();

        assertThat(metadata.studyInstanceUid()).isEqualTo(STUDY);
        assertThat(metadata.patientId()).isEqualTo("TEST-0001");
        assertThat(metadata.patientName()).isEqualTo("Müller^Anna");
        assertThat(metadata.patientBirthDate()).isEqualTo(LocalDate.of(1970, 1, 31));
        assertThat(metadata.accessionNumber()).isEqualTo("ACC-42");
        assertThat(metadata.studyDate()).isEqualTo(LocalDate.of(2024, 3, 15));
        assertThat(metadata.studyDescription()).isEqualTo("CT Thorax");
        assertThat(metadata.modalities()).containsExactly("CT", "SR");
        assertThat(metadata.instanceCount()).isEqualTo(3);
    }

    @Test
    void checksumIsTheSha256OfTheZipFile() throws Exception {
        addInstance(DicomTestFiles.instance(SERIES_CT, SOP_1, "CT"));

        StudyPackage study = packager.pack(STUDY).orElseThrow();

        byte[] expected = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(study.zipFile()));
        assertThat(study.sha256Base64()).isEqualTo(Base64.getEncoder().encodeToString(expected));
    }

    @Test
    void studyWithoutInstanceFilesGivesNoPackage() throws IOException {
        assertThat(packager.pack(STUDY)).isEmpty();
        assertThat(packager.pack("1.2.3.4.5")).isEmpty();
    }

    @Test
    void toStringContainsNoPatientData() throws IOException {
        addInstance(DicomTestFiles.instance(SERIES_CT, SOP_1, "CT"));

        String text = packager.pack(STUDY).orElseThrow().toString();

        assertThat(text).contains(STUDY).doesNotContain("Müller", "1970", "TEST-0001", "ACC-42");
    }

    @Test
    void leftoverZipFromACrashIsDeletedAtStartup() throws IOException {
        Path leftover = Files.writeString(base.resolve("outgoing").resolve(STUDY + ".zip"), "half a zip");

        new StudyPackager(new IncomingInstanceStore(new StorageProperties(base)), new DicomMetadataReader(),
                new StorageProperties(base));

        assertThat(leftover).doesNotExist();
    }
}
