package io.github.mesonn.dicomgateway.ingest;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.regex.Pattern;

import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.dcm4che3.io.DicomInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Reads the header of a DICOM file with dcm4che. The pixel data is not loaded. */
@Component
public class DicomMetadataReader {

    private static final Logger log = LoggerFactory.getLogger(DicomMetadataReader.class);

    /**
     * DICOM UID syntax (PS3.5 9.1): digits and dots, at most 64 characters. UIDs become file and folder names,
     * so this check also stops path traversal such as "../../etc".
     */
    private static final Pattern UID = Pattern.compile("[0-9]+(\\.[0-9]+)*");
    private static final int UID_MAX_LENGTH = 64;

    public InstanceMetadata read(Path file) {
        Attributes attrs;
        try (DicomInputStream in = new DicomInputStream(file.toFile())) {
            attrs = in.readDatasetUntilPixelData();
        } catch (IOException | RuntimeException e) {
            throw new InvalidDicomException("Not a readable DICOM file: " + e.getMessage(), e);
        }

        String sopInstanceUid = requireUid(attrs, Tag.SOPInstanceUID, "SOPInstanceUID");
        return new InstanceMetadata(
                requireUid(attrs, Tag.StudyInstanceUID, "StudyInstanceUID"),
                text(attrs, Tag.SeriesInstanceUID),
                sopInstanceUid,
                text(attrs, Tag.SOPClassUID),
                text(attrs, Tag.PatientID),
                text(attrs, Tag.PatientName),
                date(attrs, Tag.PatientBirthDate, "PatientBirthDate", sopInstanceUid),
                text(attrs, Tag.AccessionNumber),
                date(attrs, Tag.StudyDate, "StudyDate", sopInstanceUid),
                text(attrs, Tag.Modality),
                text(attrs, Tag.StudyDescription));
    }

    /** True if the value is a syntactically valid DICOM UID, and therefore safe as a file or folder name. */
    public static boolean isValidUid(String value) {
        return value != null && value.length() <= UID_MAX_LENGTH && UID.matcher(value).matches();
    }

    private static String requireUid(Attributes attrs, int tag, String name) {
        String uid = text(attrs, tag);
        if (uid == null) {
            throw new InvalidDicomException(name + " is missing");
        }
        if (!isValidUid(uid)) {
            throw new InvalidDicomException(name + " is not a valid DICOM UID");
        }
        return uid;
    }

    /** Missing tag and empty value both mean "no value"; dcm4che already removes DICOM's padding. */
    private static String text(Attributes attrs, int tag) {
        String value = attrs.getString(tag);
        return value == null || value.isBlank() ? null : value.trim();
    }

    /** DICOM DA = YYYYMMDD. An invalid date is treated as missing (logged without the value: it may be PHI). */
    private static LocalDate date(Attributes attrs, int tag, String name, String sopInstanceUid) {
        String value = text(attrs, tag);
        if (value == null) {
            return null;
        }
        try {
            return LocalDate.parse(value, DateTimeFormatter.BASIC_ISO_DATE);
        } catch (DateTimeParseException e) {
            log.warn("Ignoring invalid {} in instance {}", name, sopInstanceUid);
            return null;
        }
    }
}
