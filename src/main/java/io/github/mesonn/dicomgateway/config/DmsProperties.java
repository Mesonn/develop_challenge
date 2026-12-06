package io.github.mesonn.dicomgateway.config;

import java.net.URI;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

/**
 * Connection to the d.velop DMS. Every repository has its own category and property keys
 * ({@code GET /dms/r/{repo}/source}), so they are configuration, not code. The defaults match the local mock.
 *
 * @param baseUrl      e.g. {@code https://my-tenant.d-velop.cloud}; also the value of the {@code Origin} header
 * @param category     key of the document category for a DICOM study
 * @param chunkSize    size of one piece of the chunked upload (memory use per upload)
 * @param propertyKeys key of the DMS property for each archive field
 */
@ConfigurationProperties("gateway.dms")
public record DmsProperties(
        URI baseUrl,
        String apiKey,
        String repositoryId,
        @DefaultValue("dicom-study") String category,
        @DefaultValue("5MB") DataSize chunkSize,
        @DefaultValue PropertyKeys propertyKeys) {

    public record PropertyKeys(
            @DefaultValue("patient-id") String patientId,
            @DefaultValue("patient-name") String patientName,
            @DefaultValue("patient-birth-date") String patientBirthDate,
            @DefaultValue("study-instance-uid") String studyInstanceUid,
            @DefaultValue("accession-number") String accessionNumber,
            @DefaultValue("study-date") String studyDate,
            @DefaultValue("modalities") String modalities,
            @DefaultValue("study-description") String studyDescription) {
    }

    /** Never print the API key (a record's default toString() would). */
    @Override
    public String toString() {
        return "DmsProperties[baseUrl=" + baseUrl + ", repositoryId=" + repositoryId + ", category=" + category
                + ", chunkSize=" + chunkSize + ", apiKey=***]";
    }
}
