package io.github.mesonn.dicomgateway.study;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

import io.github.mesonn.dicomgateway.ingest.InstanceMetadata;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** The archive fields of one study, merged from the headers of all its instances. Contains PHI: never log the fields. */
public record StudyMetadata(
        String studyInstanceUid,
        String patientId,
        String patientName,
        LocalDate patientBirthDate,
        String accessionNumber,
        LocalDate studyDate,
        String studyDescription,
        List<String> modalities,
        int instanceCount) {

    private static final Logger log = LoggerFactory.getLogger(StudyMetadata.class);

    /**
     * Study and patient fields should be the same in every instance of a study. Each field takes the first value
     * that is present (an instance may leave a field empty). If instances disagree, a warning names the field, not
     * the values. Modalities are collected from all instances (a study can contain e.g. CT images and an SR report).
     */
    static StudyMetadata merge(String studyInstanceUid, List<InstanceMetadata> instances) {
        return new StudyMetadata(
                studyInstanceUid,
                first(studyInstanceUid, instances, InstanceMetadata::patientId, "PatientID"),
                first(studyInstanceUid, instances, InstanceMetadata::patientName, "PatientName"),
                first(studyInstanceUid, instances, InstanceMetadata::patientBirthDate, "PatientBirthDate"),
                first(studyInstanceUid, instances, InstanceMetadata::accessionNumber, "AccessionNumber"),
                first(studyInstanceUid, instances, InstanceMetadata::studyDate, "StudyDate"),
                first(studyInstanceUid, instances, InstanceMetadata::studyDescription, "StudyDescription"),
                instances.stream().map(InstanceMetadata::modality).filter(Objects::nonNull).distinct().sorted().toList(),
                instances.size());
    }

    private static <T> T first(String studyInstanceUid, List<InstanceMetadata> instances,
                               Function<InstanceMetadata, T> field, String name) {
        List<T> values = instances.stream().map(field).filter(Objects::nonNull).distinct().toList();
        if (values.size() > 1) {
            log.warn("Study {}: instances have different values for {}; using the first", studyInstanceUid, name);
        }
        return values.isEmpty() ? null : values.get(0);
    }

    /** Only identifiers and counts: patient data must not reach log files. */
    @Override
    public String toString() {
        return "Study[study=" + studyInstanceUid + ", instances=" + instanceCount + ", modalities=" + modalities + "]";
    }
}
