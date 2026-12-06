package io.github.mesonn.dicomgateway.dms;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.github.mesonn.dicomgateway.config.DmsProperties;
import io.github.mesonn.dicomgateway.config.DmsProperties.PropertyKeys;
import io.github.mesonn.dicomgateway.study.StudyMetadata;
import io.github.mesonn.dicomgateway.study.StudyPackage;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * The calls of the d.velop DMS App API the gateway needs (see docs/dms-api.md):
 * chunked temporary upload, create a document ({@code o2m}), search ({@code srm}).
 * Every call either succeeds or throws; there is no retry in here. The caller keeps the files and tries the whole
 * study again later, which is simple and never loses data.
 */
public class DmsClient {

    private static final MediaType HAL_JSON = MediaType.parseMediaType("application/hal+json");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final DmsProperties dms;
    private final PropertyKeys keys;
    private final RestClient http;
    private final String origin;
    private final String sourceId;

    public DmsClient(DmsProperties dms, RestClient.Builder builder) {
        this.dms = dms;
        this.keys = dms.propertyKeys();
        // Write calls need an Origin header (CSRF protection): the scheme + host of the DMS itself.
        this.origin = dms.baseUrl().getScheme() + "://" + dms.baseUrl().getRawAuthority();
        // The repository's own categories/properties; no mapping by an admin needed.
        this.sourceId = "/dms/r/" + dms.repositoryId() + "/source";
        this.http = builder
                .baseUrl(dms.baseUrl().toString())
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + dms.apiKey())
                .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {
                    String body = new String(response.getBody().readAllBytes(), UTF_8);
                    throw new DmsException(response.getStatusCode().value(), "DMS answered " + response.getStatusCode().value()
                            + " to " + request.getMethod() + " " + request.getURI().getPath() + ": " + reason(body));
                })
                .build();
    }

    /**
     * Uploads the study's ZIP and creates the document.
     *
     * @param filename the document's file name in the DMS
     * @return the DMS document id
     */
    public String archive(StudyPackage study, String filename) throws IOException {
        String contentLocationUri = upload(study.zipFile());
        return createDocument(study, filename, contentLocationUri);
    }

    /**
     * Temporary upload in pieces of {@code chunkSize}: the first piece creates the upload (201 + Location),
     * every further piece is POSTed to that Location, in order. Only one piece is in memory at a time.
     *
     * @return the Location of the upload = {@code contentLocationUri} for {@link #createDocument}
     */
    String upload(Path file) throws IOException {
        int chunkSize = Math.toIntExact(dms.chunkSize().toBytes());
        URI location = null;
        try (InputStream in = Files.newInputStream(file)) {
            byte[] chunk;
            while ((chunk = in.readNBytes(chunkSize)).length > 0) {
                if (location == null) {
                    location = http.post().uri("/dms/r/{repo}/blob/chunk/", dms.repositoryId())
                            .header(HttpHeaders.ORIGIN, origin)
                            .contentType(MediaType.APPLICATION_OCTET_STREAM)
                            .body(chunk)
                            .retrieve().toBodilessEntity().getHeaders().getLocation();
                    if (location == null) {
                        throw new DmsException(201, "DMS answered the upload without a Location header");
                    }
                } else {
                    http.post().uri(dms.baseUrl().resolve(location))
                            .header(HttpHeaders.ORIGIN, origin)
                            .contentType(MediaType.APPLICATION_OCTET_STREAM)
                            .body(chunk)
                            .retrieve().toBodilessEntity();
                }
            }
        }
        if (location == null) {
            throw new IOException("Nothing to upload: " + file + " is empty");
        }
        return location.toString();
    }

    /** @return the document id, the last path segment of the Location {@code /dms/r/{repo}/o2m/{id}?sourceId=...} */
    String createDocument(StudyPackage study, String filename, String contentLocationUri) {
        StudyMetadata metadata = study.metadata();
        StoreRequest request = new StoreRequest(
                filename,
                sourceId,
                dms.category(),
                contentLocationUri,
                new SourceProperties(
                        properties(metadata),
                        uniqueTag(study.sopInstanceUids()),     // the DMS's own duplicate recognition
                        "SHA256:" + study.sha256Base64()));     // the DMS checks the file arrived unchanged

        URI location = http.post().uri("/dms/r/{repo}/o2m", dms.repositoryId())
                .header(HttpHeaders.ORIGIN, origin)
                .contentType(HAL_JSON)
                .body(request)
                .retrieve().toBodilessEntity().getHeaders().getLocation();
        if (location == null) {
            throw new DmsException(201, "DMS created the document but sent no Location header");
        }
        String path = location.getPath();
        return path.substring(path.lastIndexOf('/') + 1);
    }

    /** @return the id of a document of this study in the DMS, if there is one */
    public Optional<String> findDocument(String studyInstanceUid) {
        SearchResult result = http.get()
                .uri(uri -> uri.path("/dms/r/{repo}/srm")
                        .queryParam("sourceid", "{sourceId}")
                        .queryParam("sourcecategories", "{categories}")
                        .queryParam("sourceproperties", "{properties}")
                        // values are encoded completely (JSON braces, quotes, slashes)
                        .build(dms.repositoryId(), sourceId,
                                JSON.writeValueAsString(List.of(dms.category())),
                                JSON.writeValueAsString(Map.of(keys.studyInstanceUid(), List.of(studyInstanceUid)))))
                .retrieve().body(SearchResult.class);
        if (result == null || result.items() == null) {
            return Optional.empty();
        }
        return result.items().stream().map(SearchResult.Item::id).findFirst();
    }

    /**
     * d.3 uses {@code uniqueTag} to recognize duplicates. It is a hash of the images' SOP Instance UIDs: the same
     * images give the same tag, in any order. The Study UID alone would not do, because a supplement document for
     * late instances has the same Study UID but different images.
     */
    static String uniqueTag(List<String> sopInstanceUids) {
        MessageDigest sha256;
        try {
            sha256 = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Every Java runtime has SHA-256", e);
        }
        sopInstanceUids.stream().sorted().forEach(uid -> sha256.update((uid + "\n").getBytes(UTF_8)));
        return Base64.getEncoder().encodeToString(sha256.digest());
    }

    /** The 8 archive fields as DMS properties. A field without a value is left out (not sent as empty). */
    List<Property> properties(StudyMetadata metadata) {
        List<Property> properties = new ArrayList<>();
        add(properties, keys.studyInstanceUid(), metadata.studyInstanceUid());
        add(properties, keys.patientId(), metadata.patientId());
        add(properties, keys.patientName(), readableName(metadata.patientName()));
        add(properties, keys.patientBirthDate(), date(metadata.patientBirthDate()));
        add(properties, keys.accessionNumber(), metadata.accessionNumber());
        add(properties, keys.studyDate(), date(metadata.studyDate()));
        add(properties, keys.studyDescription(), metadata.studyDescription());
        if (!metadata.modalities().isEmpty()) {
            properties.add(new Property(keys.modalities(), metadata.modalities()));
        }
        return properties;
    }

    private static void add(List<Property> properties, String key, String value) {
        if (value != null) {
            properties.add(new Property(key, List.of(value)));
        }
    }

    /** The DMS expects ISO dates (YYYY-MM-DD), which is what LocalDate.toString() gives. */
    private static String date(LocalDate date) {
        return date == null ? null : date.toString();
    }

    /**
     * DICOM person name {@code Family^Given^Middle^Prefix^Suffix} (optionally followed by {@code =} and other
     * spellings) → {@code "Family, Given Middle ..."}, as a person would write it.
     */
    static String readableName(String dicomName) {
        if (dicomName == null) {
            return null;
        }
        String[] parts = dicomName.split("=", -1)[0].split("\\^", -1);
        String family = parts[0].trim();
        String rest = Arrays.stream(parts).skip(1).map(String::trim).filter(part -> !part.isEmpty())
                .collect(Collectors.joining(" "));
        if (rest.isEmpty()) {
            return family.isEmpty() ? null : family;
        }
        return family.isEmpty() ? rest : family + ", " + rest;
    }

    /** The DMS sends errors as {"reason": "...", "severity": n}; anything else is shown shortened. */
    private static String reason(String body) {
        try {
            String reason = JSON.readTree(body).path("reason").asString(null);
            if (reason != null) {
                return reason;
            }
        } catch (RuntimeException notJson) {
            // fall through
        }
        return body.length() > 200 ? body.substring(0, 200) + "..." : body;
    }

    record StoreRequest(String filename, String sourceId, String sourceCategory, String contentLocationUri,
                        SourceProperties sourceProperties) {
    }

    record SourceProperties(List<Property> properties, String uniqueTag, String checkHash) {
    }

    record Property(String key, List<String> values) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record SearchResult(List<Item> items) {
        @JsonIgnoreProperties(ignoreUnknown = true)
        record Item(String id) {
        }
    }
}
