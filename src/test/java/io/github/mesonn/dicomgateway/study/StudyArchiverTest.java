package io.github.mesonn.dicomgateway.study;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import io.github.mesonn.dicomgateway.config.StorageProperties;
import io.github.mesonn.dicomgateway.dms.DmsClient;
import io.github.mesonn.dicomgateway.dms.DmsException;
import io.github.mesonn.dicomgateway.ingest.DicomMetadataReader;
import io.github.mesonn.dicomgateway.ingest.DicomTestFiles;
import io.github.mesonn.dicomgateway.ingest.IncomingInstanceStore;
import io.github.mesonn.dicomgateway.registry.ArchiveRegistry;
import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * "No data loss": received files are deleted only after the DMS confirmed the document.
 * "No duplicates": what the registry knows is not uploaded again; late instances become a supplement document.
 */
class StudyArchiverTest {

    private static final String STUDY = DicomTestFiles.STUDY_UID;
    private static final String SERIES = STUDY + ".1";

    @TempDir
    Path base;

    private final DmsClient dms = mock(DmsClient.class);
    private final ArchiveRegistry registry = mock(ArchiveRegistry.class); // empty unless a test says otherwise
    private StudyArchiver archiver;
    private Path studyDir;

    @BeforeEach
    void setUp() throws IOException {
        StorageProperties properties = new StorageProperties(base);
        IncomingInstanceStore store = new IncomingInstanceStore(properties);
        archiver = new StudyArchiver(new StudyPackager(store, new DicomMetadataReader(), properties), dms, store, registry);
        studyDir = Files.createDirectories(store.incomingDirectory().resolve(STUDY));
        addInstance(SERIES + ".1");
        addInstance(SERIES + ".2");
    }

    private void addInstance(String sopUid) {
        Attributes ds = DicomTestFiles.instance(SERIES, sopUid, "CT");
        DicomTestFiles.write(studyDir.resolve(ds.getString(Tag.SOPInstanceUID) + ".dcm"), ds);
    }

    @Test
    void filesAreDeletedAfterTheDmsConfirmedTheDocumentAndTheRegistryRecordedIt() throws IOException {
        when(dms.archive(any(), eq(STUDY + ".zip"))).thenAnswer(call -> {
            StudyPackage study = call.getArgument(0);
            assertThat(study.zipFile()).exists();
            assertThat(study.metadata().instanceCount()).isEqualTo(2);
            assertThat(filesIn(studyDir)).as("still there during the upload").isEqualTo(2);
            return "D4711";
        });

        archiver.studyComplete(STUDY);

        verify(registry).recordArchived(STUDY, List.of(SERIES + ".1", SERIES + ".2"), "D4711");
        assertThat(studyDir).doesNotExist();
        assertThat(filesIn(base.resolve("outgoing"))).as("ZIP removed").isZero();
    }

    @Test
    void filesStayWhenTheUploadFails() throws IOException {
        when(dms.archive(any(), anyString())).thenThrow(new DmsException(503, "DMS answered 503"));

        assertThatThrownBy(() -> archiver.studyComplete(STUDY)).isInstanceOf(DmsException.class);

        verify(registry, never()).recordArchived(anyString(), anyList(), anyString());
        assertThat(filesIn(studyDir)).isEqualTo(2);
        assertThat(filesIn(base.resolve("outgoing"))).as("ZIP is rebuilt on the next try").isZero();
    }

    @Test
    void instanceArrivingDuringTheUploadStaysForTheNextRound() throws IOException {
        when(dms.archive(any(), anyString())).thenAnswer(call -> {
            addInstance(SERIES + ".3"); // arrives while the upload is running
            return "D4711";
        });

        archiver.studyComplete(STUDY);

        assertThat(studyDir.resolve(SERIES + ".3.dcm")).exists();
        assertThat(filesIn(studyDir)).isEqualTo(1);
    }

    @Test
    void lateInstancesOfAnArchivedStudyBecomeASupplementDocument() throws IOException {
        when(registry.documentIds(STUDY)).thenReturn(List.of("D4711")); // the study is already in the DMS once
        when(dms.archive(any(), anyString())).thenReturn("D4712");

        archiver.studyComplete(STUDY);

        verify(dms).archive(any(), eq(STUDY + "_part2.zip"));
        verify(registry).recordArchived(STUDY, List.of(SERIES + ".1", SERIES + ".2"), "D4712");
    }

    @Test
    void filesOfInstancesAlreadyInTheDmsAreDeletedNotUploadedAgain() throws IOException {
        // e.g. the process died after the registry write but before the files were deleted
        when(registry.isArchived(SERIES + ".1")).thenReturn(true);
        when(dms.archive(any(), anyString())).thenAnswer(call -> {
            StudyPackage study = call.getArgument(0);
            assertThat(study.sopInstanceUids()).containsExactly(SERIES + ".2");
            return "D4712";
        });

        archiver.studyComplete(STUDY);

        assertThat(studyDir).doesNotExist();
    }

    @Test
    void studyWhoseInstancesAreAllInTheDmsIsNotUploaded() throws IOException {
        when(registry.isArchived(anyString())).thenReturn(true);

        archiver.studyComplete(STUDY);

        verify(dms, never()).archive(any(), anyString());
        assertThat(studyDir).doesNotExist();
    }

    private static long filesIn(Path dir) throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            return files.count();
        }
    }
}
