package io.github.mesonn.dicomgateway.ingest;

import java.time.LocalDate;

/**
 * The header fields of one received DICOM instance that the gateway needs.
 * Optional fields are {@code null} when the tag is missing or empty (common in anonymized data).
 *
 * @param patientName raw DICOM person name, e.g. {@code Doe^John}
 * @param modality    Modality (0008,0060) of this instance's series; a study can have several
 */
public record InstanceMetadata(
        String studyInstanceUid,
        String seriesInstanceUid,
        String sopInstanceUid,
        String sopClassUid,
        String patientId,
        String patientName,
        LocalDate patientBirthDate,
        String accessionNumber,
        LocalDate studyDate,
        String modality,
        String studyDescription) {

    /**
     * Only identifiers, never patient data: a record's default toString() would print every field,
     * and this object ends up in log messages.
     */
    @Override
    public String toString() {
        return "Instance[study=" + studyInstanceUid + ", sop=" + sopInstanceUid + ", modality=" + modality + "]";
    }
}
