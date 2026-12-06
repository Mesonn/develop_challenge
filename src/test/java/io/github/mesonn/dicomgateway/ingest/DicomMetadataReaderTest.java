package io.github.mesonn.dicomgateway.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Optional;

import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.dcm4che3.data.VR;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DicomMetadataReaderTest {

    private final DicomMetadataReader reader = new DicomMetadataReader();

    @TempDir
    Path dir;

    @Test
    void readsAllEightArchiveFields() {
        InstanceMetadata m = reader.read(DicomTestFiles.write(dir.resolve("a.dcm"), DicomTestFiles.completeCt()));

        assertThat(m.patientId()).isEqualTo("TEST-0001");
        assertThat(m.patientName()).isEqualTo("Müller^Anna");          // umlaut decoded via SpecificCharacterSet
        assertThat(m.patientBirthDate()).isEqualTo(LocalDate.of(1970, 1, 31));
        assertThat(m.studyInstanceUid()).isEqualTo(DicomTestFiles.STUDY_UID);
        assertThat(m.accessionNumber()).isEqualTo("ACC-42");
        assertThat(m.studyDate()).isEqualTo(LocalDate.of(2024, 3, 15));
        assertThat(m.modality()).isEqualTo("CT");
        assertThat(m.studyDescription()).isEqualTo("CT Thorax");
        assertThat(m.sopInstanceUid()).isEqualTo(DicomTestFiles.SOP_UID);
        assertThat(m.seriesInstanceUid()).isEqualTo(DicomTestFiles.SERIES_UID);
    }

    @Test
    void emptyAndMissingFieldsBecomeNull() {
        InstanceMetadata m = reader.read(DicomTestFiles.write(dir.resolve("a.dcm"), DicomTestFiles.anonymizedCt()));

        assertThat(m.patientName()).isNull();        // present but empty
        assertThat(m.patientBirthDate()).isNull();   // present but empty
        assertThat(m.accessionNumber()).isNull();    // present but empty
        assertThat(m.studyDescription()).isNull();   // missing
        assertThat(m.patientId()).isEqualTo("TEST-0001");
    }

    @Test
    void invalidDateIsTreatedAsMissing() {
        Attributes ds = DicomTestFiles.completeCt();
        ds.setString(Tag.StudyDate, VR.DA, "2024-3");

        assertThat(reader.read(DicomTestFiles.write(dir.resolve("a.dcm"), ds)).studyDate()).isNull();
    }

    @Test
    void missingStudyInstanceUidIsRejected() {
        Attributes ds = DicomTestFiles.completeCt();
        ds.remove(Tag.StudyInstanceUID);

        assertThatThrownBy(() -> reader.read(DicomTestFiles.write(dir.resolve("a.dcm"), ds)))
                .isInstanceOf(InvalidDicomException.class).hasMessageContaining("StudyInstanceUID");
    }

    @Test
    void uidThatCouldEscapeTheStorageFolderIsRejected() {
        Attributes ds = DicomTestFiles.completeCt();
        ds.setString(Tag.StudyInstanceUID, VR.UI, "../../etc");

        assertThatThrownBy(() -> reader.read(DicomTestFiles.write(dir.resolve("a.dcm"), ds)))
                .isInstanceOf(InvalidDicomException.class).hasMessageContaining("not a valid DICOM UID");
    }

    @Test
    void nonDicomDataIsRejected() throws Exception {
        Path file = Files.writeString(dir.resolve("a.dcm"), "undefined");   // what the broken channel sent in step 3

        assertThatThrownBy(() -> reader.read(file)).isInstanceOf(InvalidDicomException.class);
    }

    @Test
    void toStringContainsNoPatientData() {
        InstanceMetadata m = reader.read(DicomTestFiles.write(dir.resolve("a.dcm"), DicomTestFiles.completeCt()));

        assertThat(m.toString()).contains(DicomTestFiles.STUDY_UID)
                .doesNotContain("Müller", "1970", "TEST-0001");
    }

    @Test
    void readsRealLidcFile() {
        Optional<Path> file = DicomTestFiles.realLidcCtFile();
        assumeTrue(file.isPresent(), "LIDC test data not downloaded (scripts/download-testdata.sh)");

        InstanceMetadata m = reader.read(file.get());

        assertThat(m.patientId()).isEqualTo("LIDC-IDRI-0001");
        assertThat(m.modality()).isEqualTo("CT");
        assertThat(m.studyDate()).isEqualTo(LocalDate.of(2000, 1, 1));
        assertThat(m.studyInstanceUid()).isEqualTo("1.3.6.1.4.1.14519.5.2.1.6279.6001.298806137288633453246975630178");
        assertThat(m.patientName()).isNull();
        assertThat(m.studyDescription()).isNull();
    }
}
