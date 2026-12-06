package io.github.mesonn.dicomgateway.study;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import io.github.mesonn.dicomgateway.config.StorageProperties;
import io.github.mesonn.dicomgateway.ingest.DicomMetadataReader;
import io.github.mesonn.dicomgateway.ingest.IncomingInstanceStore;
import io.github.mesonn.dicomgateway.ingest.InstanceMetadata;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Builds the DMS document for a study: {@code outgoing/<StudyUID>.zip} containing every instance file unchanged as
 * {@code <SeriesUID>/<SOPUID>.dcm}. The archive fields are read again from the files' headers, so packing needs no
 * state besides the files themselves (works the same after a restart).
 */
@Component
public class StudyPackager {

    private static final Logger log = LoggerFactory.getLogger(StudyPackager.class);

    private final IncomingInstanceStore store;
    private final DicomMetadataReader reader;
    private final Path outgoing;

    public StudyPackager(IncomingInstanceStore store, DicomMetadataReader reader, StorageProperties properties) {
        this.store = store;
        this.reader = reader;
        this.outgoing = properties.directory().resolve("outgoing");
        try {
            Files.createDirectories(outgoing);
            deleteLeftoverPackages();
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot prepare folder " + outgoing.toAbsolutePath(), e);
        }
    }

    /** @return the package, or empty if the study has no instance files (e.g. already archived) */
    public Optional<StudyPackage> pack(String studyInstanceUid) throws IOException {
        List<Path> files = store.instanceFiles(studyInstanceUid);
        if (files.isEmpty()) {
            return Optional.empty();
        }

        Path zip = outgoing.resolve(studyInstanceUid + ".zip");
        MessageDigest sha256 = sha256();
        List<InstanceMetadata> instances = new ArrayList<>(files.size());
        // The digest sees every byte on its way to the file, so the hash needs no second read of the ZIP.
        // Files are streamed, so memory use does not depend on the study size.
        try (ZipOutputStream out = new ZipOutputStream(
                new DigestOutputStream(new BufferedOutputStream(Files.newOutputStream(zip)), sha256))) {
            out.setLevel(Deflater.BEST_SPEED);
            for (Path file : files) {
                InstanceMetadata instance = reader.read(file);
                instances.add(instance);
                out.putNextEntry(new ZipEntry(entryName(instance)));
                Files.copy(file, out);
                out.closeEntry();
            }
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(zip);
            throw e;
        }

        return Optional.of(new StudyPackage(StudyMetadata.merge(studyInstanceUid, instances), zip, Files.size(zip),
                Base64.getEncoder().encodeToString(sha256.digest()), List.copyOf(files),
                instances.stream().map(InstanceMetadata::sopInstanceUid).toList()));
    }

    /** One folder per series. The Series UID is not required at ingest, so it is only used if it is a valid UID. */
    private static String entryName(InstanceMetadata instance) {
        String series = DicomMetadataReader.isValidUid(instance.seriesInstanceUid())
                ? instance.seriesInstanceUid() : "unknown-series";
        return series + "/" + instance.sopInstanceUid() + ".dcm";
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Every Java runtime has SHA-256", e);
        }
    }

    /** A ZIP is only a by-product of the instance files; one left from a crash is rebuilt when the study is packed again. */
    private void deleteLeftoverPackages() throws IOException {
        try (DirectoryStream<Path> zips = Files.newDirectoryStream(outgoing, "*.zip")) {
            for (Path zip : zips) {
                Files.deleteIfExists(zip);
                log.info("Deleted leftover package {}", zip.getFileName());
            }
        }
    }
}
