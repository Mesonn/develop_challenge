package io.github.mesonn.dicomgateway.pull;

import java.io.IOException;
import java.net.ServerSocket;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.dcm4che3.data.UID;
import org.dcm4che3.data.VR;
import org.dcm4che3.net.ApplicationEntity;
import org.dcm4che3.net.Association;
import org.dcm4che3.net.Commands;
import org.dcm4che3.net.Connection;
import org.dcm4che3.net.Device;
import org.dcm4che3.net.Dimse;
import org.dcm4che3.net.Status;
import org.dcm4che3.net.TransferCapability;
import org.dcm4che3.net.pdu.PresentationContext;
import org.dcm4che3.net.service.AbstractDicomService;
import org.dcm4che3.net.service.BasicCEchoSCP;
import org.dcm4che3.net.service.DicomServiceRegistry;

/**
 * A tiny PACS for tests: a real dcm4che SCP on a free local port. It answers C-ECHO, answers C-FIND with the
 * prepared matches and C-MOVE with the prepared counts, and records what it was asked.
 */
final class FakePacs implements AutoCloseable {

    /** What the PACS received: who asked (calling AE), the command and the identifier (query keys). */
    record Request(String callingAet, Attributes command, Attributes keys) {
    }

    final int port;
    final List<Request> finds = new CopyOnWriteArrayList<>();
    final List<Request> moves = new CopyOnWriteArrayList<>();
    volatile List<Attributes> matches = List.of();
    volatile int moveStatus = Status.Success;
    volatile int moveCompleted;
    volatile int moveFailed;

    private final Device device = new Device("fake-pacs");
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();

    FakePacs(String aeTitle) throws Exception {
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        Connection connection = new Connection("dicom", "127.0.0.1", port);
        device.addConnection(connection);
        ApplicationEntity ae = new ApplicationEntity(aeTitle); // associations to any other called AE are rejected
        ae.setAssociationAcceptor(true);
        ae.addConnection(connection);
        ae.addTransferCapability(new TransferCapability(null, "*", TransferCapability.Role.SCP, "*"));
        device.addApplicationEntity(ae);

        DicomServiceRegistry services = new DicomServiceRegistry();
        services.addDicomService(new BasicCEchoSCP());
        services.addDicomService(new AbstractDicomService(UID.StudyRootQueryRetrieveInformationModelFind) {
            @Override
            protected void onDimseRQ(Association as, PresentationContext pc, Dimse dimse, Attributes command,
                                     Attributes keys) throws IOException {
                finds.add(new Request(as.getCallingAET(), command, keys));
                for (Attributes match : matches) {
                    as.writeDimseRSP(pc, Commands.mkCFindRSP(command, Status.Pending), match);
                }
                as.writeDimseRSP(pc, Commands.mkCFindRSP(command, Status.Success));
            }
        });
        services.addDicomService(new AbstractDicomService(UID.StudyRootQueryRetrieveInformationModelMove) {
            @Override
            protected void onDimseRQ(Association as, PresentationContext pc, Dimse dimse, Attributes command,
                                     Attributes keys) throws IOException {
                moves.add(new Request(as.getCallingAET(), command, keys));
                Attributes response = Commands.mkCMoveRSP(command, moveStatus);
                response.setInt(Tag.NumberOfCompletedSuboperations, VR.US, moveCompleted);
                response.setInt(Tag.NumberOfFailedSuboperations, VR.US, moveFailed);
                response.setInt(Tag.NumberOfWarningSuboperations, VR.US, 0);
                as.writeDimseRSP(pc, response);
            }
        });
        device.setDimseRQHandler(services);
        device.setExecutor(executor);
        device.setScheduledExecutor(timer);
        device.bindConnections();
    }

    static Attributes match(String studyInstanceUid, String modalities, int instances) {
        Attributes match = new Attributes();
        match.setString(Tag.QueryRetrieveLevel, VR.CS, "STUDY");
        match.setString(Tag.StudyInstanceUID, VR.UI, studyInstanceUid);
        match.setString(Tag.StudyDate, VR.DA, "20000101");
        match.setString(Tag.ModalitiesInStudy, VR.CS, modalities.split("\\\\"));
        match.setInt(Tag.NumberOfStudyRelatedInstances, VR.IS, instances);
        return match;
    }

    @Override
    public void close() {
        device.unbindConnections();
        executor.shutdownNow();
        timer.shutdownNow();
    }
}
