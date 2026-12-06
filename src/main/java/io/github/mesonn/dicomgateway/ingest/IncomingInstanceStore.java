package io.github.mesonn.dicomgateway.ingest;

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.WRITE;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import io.github.mesonn.dicomgateway.config.StorageProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * File storage for received instances. Layout below {@code gateway.storage.directory}:
 * <pre>
 *   tmp/&lt;uuid&gt;.part                        while a request is being received
 *   incoming/&lt;StudyUID&gt;/&lt;SOPUID&gt;.dcm     received and on disk, waiting for the DMS upload
 *   rejected/&lt;time&gt;_&lt;uuid&gt;.dcm            not usable as DICOM, kept for analysis instead of being dropped
 * </pre>
 * The sender gets its success answer only after the file is in {@code incoming/} (see {@link InstanceIngestService}).
 */
@Component
public class IncomingInstanceStore {

    private static final Logger log = LoggerFactory.getLogger(IncomingInstanceStore.class);
    private static final DateTimeFormatter REJECT_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final Path tmp;
    private final Path incoming;
    private final Path rejected;

    public IncomingInstanceStore(StorageProperties properties) {
        Path base = properties.directory();
        this.tmp = base.resolve("tmp");
        this.incoming = base.resolve("incoming");
        this.rejected = base.resolve("rejected");
        try {
            Files.createDirectories(tmp);
            Files.createDirectories(incoming);
            Files.createDirectories(rejected);
            deleteUnfinishedReceives();
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot prepare storage folder " + base.toAbsolutePath(), e);
        }
        log.info("Storing received instances in {}", incoming.toAbsolutePath());
    }

    public Path incomingDirectory() {
        return incoming;
    }

    /** Study folders in {@code incoming/}: every study that was received but is not archived yet. */
    public List<String> studiesWaiting() throws IOException {
        try (Stream<Path> dirs = Files.list(incoming)) {
            return dirs.filter(Files::isDirectory).map(dir -> dir.getFileName().toString()).sorted().toList();
        }
    }

    /** The received instance files of one study, sorted by name; empty if there are none. */
    public List<Path> instanceFiles(String studyInstanceUid) throws IOException {
        Path studyDir = incoming.resolve(studyInstanceUid);
        if (!Files.isDirectory(studyDir)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(studyDir)) {
            return files.filter(file -> file.getFileName().toString().endsWith(".dcm")).sorted().toList();
        }
    }

    /** The SOP Instance UID of a file from {@link #instanceFiles}: they are named {@code <SOPUID>.dcm}. */
    public static String sopInstanceUid(Path instanceFile) {
        String name = instanceFile.getFileName().toString();
        return name.substring(0, name.length() - ".dcm".length());
    }

    /** Writes the request body to a new temporary file and forces it to disk (fsync) before returning. */
    public Path receive(InputStream body) throws IOException {
        Path file = tmp.resolve(UUID.randomUUID() + ".part");
        try (FileChannel channel = FileChannel.open(file, CREATE_NEW, WRITE)) {
            body.transferTo(Channels.newOutputStream(channel));
            channel.force(true);
        } catch (IOException e) {
            Files.deleteIfExists(file);
            throw e;
        }
        return file;
    }

    /**
     * Moves a received file to {@code incoming/<StudyUID>/<SOPUID>.dcm}.
     * The move is atomic: the file is either complete there or not there at all.
     *
     * @return true if this instance was already there (a re-delivery); the new copy replaces it
     */
    public boolean accept(Path received, InstanceMetadata metadata) throws IOException {
        // The UIDs were validated by DicomMetadataReader (digits and dots only), so they are safe as path names.
        Path studyDir = Files.createDirectories(incoming.resolve(metadata.studyInstanceUid()));
        Path target = studyDir.resolve(metadata.sopInstanceUid() + ".dcm");
        boolean alreadyThere = Files.exists(target);
        // On Linux/macOS (rename) and Windows (MoveFileEx) an atomic move replaces an existing target.
        Files.move(received, target, ATOMIC_MOVE);
        return alreadyThere;
    }

    /**
     * Deletes the files of a study after the DMS confirmed the upload: exactly the given files, then the study folder
     * if it is empty. A file that arrived during the upload is not in the list, so it stays for the next round.
     */
    public void deleteArchived(String studyInstanceUid, List<Path> archivedFiles) throws IOException {
        for (Path file : archivedFiles) {
            Files.deleteIfExists(file);
        }
        try {
            Files.deleteIfExists(incoming.resolve(studyInstanceUid));
        } catch (DirectoryNotEmptyException newInstanceArrived) {
            // keep the folder: the new instance has started its own quiet period
        }
        // If an instance arrives exactly between this delete and its own move into the folder, its move fails,
        // the sender gets an error and sends it again: nothing is lost.
    }

    /** Keeps unusable data in {@code rejected/} instead of deleting it. */
    public Path reject(Path received) throws IOException {
        String name = LocalDateTime.now().format(REJECT_TIME) + "_" + received.getFileName().toString().replace(".part", ".dcm");
        return Files.move(received, rejected.resolve(name), ATOMIC_MOVE);
    }

    /**
     * A .part file left over from a crash belongs to a request that never got a success answer,
     * so the sender (BridgeLink's queue) still has the instance and sends it again. Safe to delete.
     */
    private void deleteUnfinishedReceives() throws IOException {
        try (DirectoryStream<Path> parts = Files.newDirectoryStream(tmp, "*.part")) {
            for (Path part : parts) {
                Files.deleteIfExists(part);
                log.info("Deleted unfinished receive {}", part.getFileName());
            }
        }
    }
}
