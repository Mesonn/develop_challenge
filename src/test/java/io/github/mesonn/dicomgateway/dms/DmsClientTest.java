package io.github.mesonn.dicomgateway.dms;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withCreatedEntity;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import io.github.mesonn.dicomgateway.config.DmsProperties;
import io.github.mesonn.dicomgateway.study.StudyMetadata;
import io.github.mesonn.dicomgateway.study.StudyPackage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.util.unit.DataSize;
import org.springframework.web.client.RestClient;

/** Every request the gateway sends to the DMS, checked header by header and byte by byte (no network). */
class DmsClientTest {

    private static final String BASE = "http://dms.test";
    private static final String REPO = BASE + "/dms/r/repo-1";
    private static final String STUDY = "1.2.826.0.1.3680043.2.1125.1.1";

    @TempDir
    Path dir;

    private MockRestServiceServer dms;
    private DmsClient client;

    @BeforeEach
    void setUp() {
        DmsProperties properties = new DmsProperties(URI.create(BASE), "key-1", "repo-1", "dicom-study",
                DataSize.ofBytes(1024), new DmsProperties.PropertyKeys("patient-id", "patient-name",
                "patient-birth-date", "study-instance-uid", "accession-number", "study-date", "modalities",
                "study-description"));
        RestClient.Builder builder = RestClient.builder();
        dms = MockRestServiceServer.bindTo(builder).build();
        client = new DmsClient(properties, builder);
    }

    private StudyPackage study(StudyMetadata metadata, int zipSize) throws IOException {
        byte[] zip = new byte[zipSize];
        new Random(42).nextBytes(zip);
        Path file = Files.write(dir.resolve(STUDY + ".zip"), zip);
        return new StudyPackage(metadata, file, zipSize, "q2FzaA==", List.of(), List.of(STUDY + ".1.1", STUDY + ".1.2"));
    }

    private static StudyMetadata complete() {
        return new StudyMetadata(STUDY, "TEST-0001", "Müller^Anna", LocalDate.of(1970, 1, 31), "ACC-42",
                LocalDate.of(2024, 3, 15), "CT Thorax", List.of("CT", "SR"), 3);
    }

    @Test
    void archiveUploadsTheZipInChunksThenCreatesTheDocument() throws IOException {
        StudyPackage study = study(complete(), 2500); // chunk size 1024 → 3 pieces
        byte[] zip = Files.readAllBytes(study.zipFile());

        dms.expect(requestTo(REPO + "/blob/chunk/")).andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer key-1"))
                .andExpect(header("Origin", BASE))
                .andExpect(content().contentType(MediaType.APPLICATION_OCTET_STREAM))
                .andExpect(content().bytes(Arrays.copyOfRange(zip, 0, 1024)))
                .andRespond(withCreatedEntity(URI.create("/dms/r/repo-1/blob/chunk/upload-7")));
        dms.expect(requestTo(REPO + "/blob/chunk/upload-7")).andExpect(method(HttpMethod.POST))
                .andExpect(header("Origin", BASE))
                .andExpect(content().bytes(Arrays.copyOfRange(zip, 1024, 2048)))
                .andRespond(withSuccess());
        dms.expect(requestTo(REPO + "/blob/chunk/upload-7"))
                .andExpect(content().bytes(Arrays.copyOfRange(zip, 2048, 2500)))
                .andRespond(withSuccess());
        dms.expect(requestTo(REPO + "/o2m")).andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer key-1"))
                .andExpect(header("Origin", BASE))
                .andExpect(content().contentTypeCompatibleWith("application/hal+json"))
                .andExpect(jsonPath("$.filename").value(STUDY + "_part2.zip")) // the caller's name, not the local file's
                .andExpect(jsonPath("$.sourceId").value("/dms/r/repo-1/source"))
                .andExpect(jsonPath("$.sourceCategory").value("dicom-study"))
                .andExpect(jsonPath("$.contentLocationUri").value("/dms/r/repo-1/blob/chunk/upload-7"))
                .andExpect(jsonPath("$.sourceProperties.uniqueTag").value(DmsClient.uniqueTag(study.sopInstanceUids())))
                .andExpect(jsonPath("$.sourceProperties.checkHash").value("SHA256:q2FzaA=="))
                .andExpect(property("study-instance-uid", STUDY))
                .andExpect(property("patient-id", "TEST-0001"))
                .andExpect(property("patient-name", "Müller, Anna"))
                .andExpect(property("patient-birth-date", "1970-01-31"))
                .andExpect(property("accession-number", "ACC-42"))
                .andExpect(property("study-date", "2024-03-15"))
                .andExpect(property("study-description", "CT Thorax"))
                .andExpect(jsonPath("$.sourceProperties.properties[?(@.key == 'modalities')].values[*]")
                        .value(containsInAnyOrder("CT", "SR")))
                .andRespond(withCreatedEntity(URI.create("/dms/r/repo-1/o2m/D4711?sourceId=%2Fdms%2Fr%2Frepo-1%2Fsource")));

        assertThat(client.archive(study, STUDY + "_part2.zip")).isEqualTo("D4711");
        dms.verify();
    }

    @Test
    void uniqueTagIsTheSameForTheSameImagesInAnyOrder() {
        String tag = DmsClient.uniqueTag(List.of("1.2.3.1", "1.2.3.2"));

        assertThat(DmsClient.uniqueTag(List.of("1.2.3.2", "1.2.3.1"))).isEqualTo(tag);
        assertThat(DmsClient.uniqueTag(List.of("1.2.3.1", "1.2.3.2", "1.2.3.3"))).isNotEqualTo(tag);
        assertThat(DmsClient.uniqueTag(List.of("1.2.3.1", "1.2.3.2"))).hasSize(44); // Base64 of 32 bytes
    }

    private static org.springframework.test.web.client.RequestMatcher property(String key, String value) {
        return jsonPath("$.sourceProperties.properties[?(@.key == '" + key + "')].values[0]").value(value);
    }

    @Test
    void fieldsWithoutValueAreNotSent() throws IOException {
        StudyMetadata anonymized = new StudyMetadata(STUDY, "LIDC-IDRI-0001", null, null, null,
                LocalDate.of(2000, 1, 1), null, List.of("CT"), 133);
        StudyPackage study = study(anonymized, 10);

        dms.expect(requestTo(REPO + "/blob/chunk/"))
                .andRespond(withCreatedEntity(URI.create("/dms/r/repo-1/blob/chunk/upload-8")));
        dms.expect(requestTo(REPO + "/o2m"))
                .andExpect(jsonPath("$.sourceProperties.properties[*].key")
                        .value(containsInAnyOrder("study-instance-uid", "patient-id", "study-date", "modalities")))
                .andRespond(withCreatedEntity(URI.create("/dms/r/repo-1/o2m/D4712")));

        assertThat(client.archive(study, STUDY + ".zip")).isEqualTo("D4712");
        dms.verify();
    }

    @Test
    void searchFindsTheDocumentOfAStudyByItsUid() {
        String expectedQuery = "sourceid=/dms/r/repo-1/source&sourcecategories=[\"dicom-study\"]"
                + "&sourceproperties={\"study-instance-uid\":[\"" + STUDY + "\"]}";
        dms.expect(requestTo(startsWith(REPO + "/srm?"))).andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer key-1"))
                .andExpect(request -> assertThat(URLDecoder.decode(request.getURI().getRawQuery(), UTF_8))
                        .isEqualTo(expectedQuery))
                .andRespond(withSuccess("{\"page\":1,\"items\":[{\"id\":\"D000000042\",\"sourceProperties\":[]}]}",
                        MediaType.APPLICATION_JSON));
        dms.expect(requestTo(startsWith(REPO + "/srm?")))
                .andRespond(withSuccess("{\"page\":1,\"items\":[]}", MediaType.APPLICATION_JSON));

        assertThat(client.findDocument(STUDY)).contains("D000000042");
        assertThat(client.findDocument(STUDY)).isEmpty();
        dms.verify();
    }

    @Test
    void dmsErrorIsReportedWithStatusAndReason() throws IOException {
        StudyPackage study = study(complete(), 10);
        dms.expect(requestTo(REPO + "/blob/chunk/"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"reason\":\"Origin header missing\",\"severity\":3}"));

        assertThatThrownBy(() -> client.archive(study, STUDY + ".zip"))
                .isInstanceOf(DmsException.class)
                .hasMessageContaining("403")
                .hasMessageContaining("Origin header missing")
                .extracting(e -> ((DmsException) e).status()).isEqualTo(403);
    }

    @Test
    void dicomPersonNamesBecomeReadable() {
        assertThat(DmsClient.readableName("Müller^Anna")).isEqualTo("Müller, Anna");
        assertThat(DmsClient.readableName("Müller^Anna^Maria")).isEqualTo("Müller, Anna Maria");
        assertThat(DmsClient.readableName("Müller")).isEqualTo("Müller");
        assertThat(DmsClient.readableName("^Anna")).isEqualTo("Anna");
        assertThat(DmsClient.readableName("Yamada^Tarou=山田^太郎")).isEqualTo("Yamada, Tarou");
        assertThat(DmsClient.readableName("^^")).isNull();
        assertThat(DmsClient.readableName(null)).isNull();
    }

    @Test
    void apiKeyIsNotPrintedWithTheConfiguration() {
        DmsProperties properties = new DmsProperties(URI.create(BASE), "secret-key-123", "repo-1", "dicom-study",
                DataSize.ofMegabytes(5), null);
        assertThat(properties.toString()).doesNotContain("secret-key-123");
    }
}
