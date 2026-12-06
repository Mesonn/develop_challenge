package io.github.mesonn.dicomgateway.ingest;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.stream.Stream;

import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.dcm4che3.data.UID;
import org.dcm4che3.data.VR;
import org.dcm4che3.io.DicomOutputStream;

/** Builds small synthetic DICOM files for tests (no real patient data, no downloads needed). */
public final class DicomTestFiles {

    public static final String STUDY_UID = "1.2.826.0.1.3680043.2.1125.1.1";
    public static final String SERIES_UID = "1.2.826.0.1.3680043.2.1125.1.1.1";
    public static final String SOP_UID = "1.2.826.0.1.3680043.2.1125.1.1.1.1";

    private DicomTestFiles() {
    }

    /** A CT instance with all 8 archive fields filled. */
    public static Attributes completeCt() {
        Attributes ds = new Attributes();
        ds.setString(Tag.SpecificCharacterSet, VR.CS, "ISO_IR 100");
        ds.setString(Tag.SOPClassUID, VR.UI, UID.CTImageStorage);
        ds.setString(Tag.SOPInstanceUID, VR.UI, SOP_UID);
        ds.setString(Tag.StudyInstanceUID, VR.UI, STUDY_UID);
        ds.setString(Tag.SeriesInstanceUID, VR.UI, SERIES_UID);
        ds.setString(Tag.PatientID, VR.LO, "TEST-0001");
        ds.setString(Tag.PatientName, VR.PN, "Müller^Anna");
        ds.setString(Tag.PatientBirthDate, VR.DA, "19700131");
        ds.setString(Tag.AccessionNumber, VR.SH, "ACC-42");
        ds.setString(Tag.StudyDate, VR.DA, "20240315");
        ds.setString(Tag.Modality, VR.CS, "CT");
        ds.setString(Tag.StudyDescription, VR.LO, "CT Thorax");
        ds.setBytes(Tag.PixelData, VR.OW, new byte[64]);
        return ds;
    }

    /** A complete instance of the test study with its own series, SOP UID and modality. */
    public static Attributes instance(String seriesUid, String sopUid, String modality) {
        Attributes ds = completeCt();
        ds.setString(Tag.SeriesInstanceUID, VR.UI, seriesUid);
        ds.setString(Tag.SOPInstanceUID, VR.UI, sopUid);
        ds.setString(Tag.Modality, VR.CS, modality);
        return ds;
    }

    /** Like the LIDC-IDRI test data: name, birth date and accession number empty, description missing. */
    public static Attributes anonymizedCt() {
        Attributes ds = completeCt();
        ds.setNull(Tag.PatientName, VR.PN);
        ds.setNull(Tag.PatientBirthDate, VR.DA);
        ds.setNull(Tag.AccessionNumber, VR.SH);
        ds.remove(Tag.StudyDescription);
        return ds;
    }

    /** A DICOM Part 10 file: 128-byte preamble, "DICM", file meta header, dataset. */
    public static byte[] toBytes(Attributes ds) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DicomOutputStream out = new DicomOutputStream(bytes, UID.ExplicitVRLittleEndian)) {
            out.writeDataset(Attributes.createFileMetaInformation(
                    ds.getString(Tag.SOPInstanceUID), ds.getString(Tag.SOPClassUID), UID.ExplicitVRLittleEndian), ds);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.toByteArray();
    }

    public static Path write(Path file, Attributes ds) {
        try {
            return Files.write(file, toBytes(ds));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** First file of the downloaded LIDC-IDRI CT series, if scripts/download-testdata.sh was run. */
    public static Optional<Path> realLidcCtFile() {
        Path series = Path.of("testdata/LIDC-IDRI-0001/1.3.6.1.4.1.14519.5.2.1.6279.6001.179049373636438705059720603192");
        if (!Files.isDirectory(series)) {
            return Optional.empty();
        }
        try (Stream<Path> files = Files.list(series)) {
            return files.filter(f -> f.toString().endsWith(".dcm")).sorted().findFirst();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
