package io.github.mesonn.dicomgateway.pull;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

import io.github.mesonn.dicomgateway.config.PullProperties;
import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.dcm4che3.data.UID;
import org.dcm4che3.data.VR;
import org.dcm4che3.net.ApplicationEntity;
import org.dcm4che3.net.Association;
import org.dcm4che3.net.Connection;
import org.dcm4che3.net.Device;
import org.dcm4che3.net.DimseRSP;
import org.dcm4che3.net.IncompatibleConnectionException;
import org.dcm4che3.net.Priority;
import org.dcm4che3.net.Status;
import org.dcm4che3.net.pdu.AAssociateRQ;
import org.dcm4che3.net.pdu.PresentationContext;
import org.springframework.stereotype.Component;

/**
 * Our DICOM client (SCU) towards the PACS, built on dcm4che-net: C-ECHO, C-FIND and C-MOVE in the Study Root
 * Query/Retrieve Information Model.
 *
 * One association per operation: a little slower than one association per round, but every operation starts clean
 * and a broken association never affects the next one. The PACS address comes with every call, so settings changed
 * at runtime take effect in the next round.
 */
@Component
public class PacsClient implements AutoCloseable {

    /** Implicit VR Little Endian: the default transfer syntax every DICOM node must accept (PS3.5, 10.1). */
    private static final String DEFAULT_TRANSFER_SYNTAX = UID.ImplicitVRLittleEndian;

    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final ScheduledExecutorService timeouts = Executors.newSingleThreadScheduledExecutor();
    private final ApplicationEntity localAe = new ApplicationEntity("DMSGATEWAY");
    private final Connection local = new Connection();

    public PacsClient() {
        local.setConnectTimeout(5_000);    // TCP connect
        local.setRequestTimeout(10_000);   // A-ASSOCIATE-RQ until accepted or rejected
        local.setResponseTimeout(60_000);  // C-ECHO / C-FIND: until the next response
        local.setRetrieveTimeout(300_000); // C-MOVE: until the next response (Orthanc answers after every image)
        local.setReleaseTimeout(5_000);
        Device device = new Device("dicom-dms-gateway");
        device.addConnection(local);
        device.addApplicationEntity(localAe);
        localAe.addConnection(local);
        device.setExecutor(executor);
        device.setScheduledExecutor(timeouts);
    }

    /** C-ECHO: is the PACS reachable and does it accept us? */
    public void echo(PullProperties settings) {
        int status = withAssociation(settings, UID.Verification, as -> {
            DimseRSP rsp = as.cecho();
            rsp.next();
            return rsp.getCommand().getInt(Tag.Status, -1);
        });
        if (status != Status.Success) {
            throw new PacsException("C-ECHO to " + settings.pacs() + " answered status " + hex(status));
        }
    }

    /**
     * C-FIND at STUDY level in the configured date range. With a modality filter there is one query per modality
     * (one value per matching key is what every PACS supports); a study found twice is returned once.
     */
    public List<FoundStudy> findStudies(PullProperties settings) {
        List<String> modalities = settings.modalities().isEmpty()
                ? Collections.singletonList(null) : settings.modalities();
        Map<String, FoundStudy> found = new LinkedHashMap<>();
        for (String modality : modalities) {
            Attributes keys = studyQuery(settings.studyDateFrom(), settings.studyDateTo(), modality);
            for (FoundStudy study : find(settings, keys)) {
                found.putIfAbsent(study.studyInstanceUid(), study);
            }
        }
        return List.copyOf(found.values());
    }

    /**
     * C-MOVE: asks the PACS to send the whole study to our own AE title (the BridgeLink listener). Returns when the
     * PACS has finished sending.
     */
    public MoveResult move(PullProperties settings, String studyInstanceUid) {
        Attributes keys = new Attributes();
        keys.setString(Tag.QueryRetrieveLevel, VR.CS, "STUDY");
        keys.setString(Tag.StudyInstanceUID, VR.UI, studyInstanceUid);
        return withAssociation(settings, UID.StudyRootQueryRetrieveInformationModelMove, as -> {
            DimseRSP rsp = as.cmove(UID.StudyRootQueryRetrieveInformationModelMove, Priority.NORMAL, keys, null,
                    settings.aeTitle());
            Attributes last = null;
            while (rsp.next()) { // "pending" responses report progress, the last one is the result
                last = rsp.getCommand();
            }
            if (last == null) {
                throw new PacsException("C-MOVE at " + settings.pacs() + ": no response");
            }
            return MoveResult.of(last);
        });
    }

    /**
     * The query keys. In C-FIND an empty attribute is a return key ("send me this value"), a filled one is a
     * matching key ("only studies with this value").
     */
    static Attributes studyQuery(LocalDate from, LocalDate to, String modality) {
        Attributes keys = new Attributes();
        keys.setString(Tag.QueryRetrieveLevel, VR.CS, "STUDY");
        keys.setNull(Tag.StudyInstanceUID, VR.UI);
        String dateRange = studyDateRange(from, to);
        if (dateRange == null) {
            keys.setNull(Tag.StudyDate, VR.DA);
        } else {
            keys.setString(Tag.StudyDate, VR.DA, dateRange);
        }
        if (modality == null) {
            keys.setNull(Tag.ModalitiesInStudy, VR.CS);
        } else {
            keys.setString(Tag.ModalitiesInStudy, VR.CS, modality);
        }
        keys.setNull(Tag.NumberOfStudyRelatedInstances, VR.IS);
        return keys;
    }

    /** DICOM range matching (PS3.4, C.2.2.2.5): "20000101-20001231", "20000101-" (from), "-20001231" (until). */
    static String studyDateRange(LocalDate from, LocalDate to) {
        if (from == null && to == null) {
            return null;
        }
        DateTimeFormatter da = DateTimeFormatter.BASIC_ISO_DATE; // yyyyMMdd, the DICOM DA format
        return (from == null ? "" : from.format(da)) + "-" + (to == null ? "" : to.format(da));
    }

    private List<FoundStudy> find(PullProperties settings, Attributes keys) {
        return withAssociation(settings, UID.StudyRootQueryRetrieveInformationModelFind, as -> {
            List<FoundStudy> studies = new ArrayList<>();
            DimseRSP rsp = as.cfind(UID.StudyRootQueryRetrieveInformationModelFind, Priority.NORMAL, keys, null, 0);
            while (rsp.next()) {
                int status = rsp.getCommand().getInt(Tag.Status, -1);
                if (Status.isPending(status)) {
                    Attributes match = rsp.getDataset();
                    if (match != null && match.getString(Tag.StudyInstanceUID) != null) {
                        studies.add(foundStudy(match));
                    }
                } else if (status != Status.Success) {
                    throw new PacsException("C-FIND at " + settings.pacs() + " failed with status " + hex(status));
                }
            }
            return studies;
        });
    }

    private static FoundStudy foundStudy(Attributes match) {
        String[] modalities = match.getStrings(Tag.ModalitiesInStudy);
        Integer instances = match.containsValue(Tag.NumberOfStudyRelatedInstances)
                ? match.getInt(Tag.NumberOfStudyRelatedInstances, 0) : null;
        return new FoundStudy(match.getString(Tag.StudyInstanceUID), match.getString(Tag.StudyDate),
                modalities == null ? List.of() : Arrays.asList(modalities), instances);
    }

    private <T> T withAssociation(PullProperties settings, String sopClass, DicomWork<T> work) {
        AAssociateRQ rq = new AAssociateRQ();
        rq.setCallingAET(settings.aeTitle());
        rq.setCalledAET(settings.pacs().aeTitle());
        rq.addPresentationContext(new PresentationContext(1, sopClass, DEFAULT_TRANSFER_SYNTAX));
        Connection remote = new Connection(null, settings.pacs().host(), settings.pacs().port());
        Association as;
        try {
            as = localAe.connect(local, remote, rq);
        } catch (IOException | IncompatibleConnectionException | GeneralSecurityException e) {
            // e.g. "Connection refused" (PACS down, wrong port) or an A-ASSOCIATE-RJ (PACS does not know our AE)
            throw new PacsException("No association with " + settings.pacs() + " as " + settings.aeTitle() + ": "
                    + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PacsException("Interrupted while connecting to " + settings.pacs(), e);
        }
        try {
            return work.run(as);
        } catch (IOException e) {
            throw new PacsException("DICOM exchange with " + settings.pacs() + " failed: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PacsException("Interrupted during DICOM exchange with " + settings.pacs(), e);
        } finally {
            release(as);
        }
    }

    private static void release(Association as) {
        try {
            if (as.isReadyForDataTransfer()) {
                as.release();
            }
        } catch (IOException e) {
            as.abort(); // the operation itself is done; just drop the connection
        }
    }

    private static String hex(int status) {
        return String.format("%04X", status & 0xFFFF);
    }

    @Override
    public void close() {
        executor.shutdownNow();
        timeouts.shutdownNow();
    }

    @FunctionalInterface
    private interface DicomWork<T> {
        T run(Association as) throws IOException, InterruptedException;
    }
}
