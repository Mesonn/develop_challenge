import com.mirth.connect.connectors.dimse.DICOMReceiverProperties;
import com.mirth.connect.connectors.http.HttpDispatcherProperties;
import com.mirth.connect.model.Channel;
import com.mirth.connect.model.Connector;
import com.mirth.connect.model.Filter;
import com.mirth.connect.model.Transformer;
import com.mirth.connect.model.converters.ObjectXMLSerializer;
import com.mirth.connect.plugins.datatypes.dicom.DICOMDataTypeProperties;
import com.mirth.connect.plugins.datatypes.raw.RawDataTypeProperties;
import com.mirth.connect.plugins.javascriptstep.JavaScriptStep;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Builds the gateway channel with BridgeLink's own model classes so every default value is correct,
 * instead of hand-writing ~180 lines of channel XML.
 *
 * Run inside the BridgeLink container (it has a JDK and all jars):
 *   docker compose cp bridgelink/tools/GenerateChannel.java bridgelink:/tmp/
 *   docker compose exec -w /opt/bridgelink bridgelink bash -c \
 *     'java -cp "$(find server-lib extensions -name "*.jar" | tr "\n" ":")" /tmp/GenerateChannel.java' > channel.xml
 * Then replace the concrete values with the placeholders {{DICOM_PORT}}, {{AE_TITLE}} and {{INGEST_URL}}
 * to get bridgelink/channel/dicom-gateway-listener.xml.
 */
public class GenerateChannel {
    public static void main(String[] args) throws Exception {
        ObjectXMLSerializer.getInstance().init("26.9.0");

        // Source: DICOM Listener (C-ECHO + C-STORE SCP)
        DICOMReceiverProperties dicom = new DICOMReceiverProperties();
        dicom.getListenerConnectorProperties().setHost("0.0.0.0");
        dicom.getListenerConnectorProperties().setPort("11112");
        dicom.setApplicationEntity("DMSGATEWAY");

        Connector source = new Connector();
        source.setMetaDataId(0);
        source.setName("sourceConnector");
        source.setMode(Connector.Mode.SOURCE);
        source.setTransportName("DICOM Listener");
        source.setProperties(dicom);
        source.setTransformer(dicomTransformer());
        source.setFilter(new Filter());
        source.setEnabled(true);

        // Destination: HTTP POST of the complete DICOM instance to the gateway app; queue + retry on failure
        HttpDispatcherProperties http = new HttpDispatcherProperties();
        http.setHost("http://host.docker.internal:8080/api/instances");
        http.setMethod("post");
        http.setContentType("application/dicom");
        http.setDataTypeBinary(true);              // content is Base64 -> sent as raw bytes
        http.setContent("${message.rawData}");     // the received DICOM file (Base64), unchanged
        http.setHeadersMap(new java.util.LinkedHashMap<>(Map.of(
                "X-Calling-AET", new java.util.ArrayList<>(List.of("${remoteApplicationEntityTitle}")))));
        http.getDestinationConnectorProperties().setQueueEnabled(true);   // queue on failure ...
        http.getDestinationConnectorProperties().setSendFirst(true);      // ... after trying once directly
        http.getDestinationConnectorProperties().setRetryIntervalMillis(10000);

        Connector dest = new Connector();
        dest.setMetaDataId(1);
        dest.setName("Forward to gateway app");
        dest.setMode(Connector.Mode.DESTINATION);
        dest.setTransportName("HTTP Sender");
        dest.setProperties(http);
        dest.setTransformer(dicomTransformer());
        dest.setResponseTransformer(stopRetryOn400());
        dest.setFilter(new Filter());
        dest.setEnabled(true);

        Channel channel = new Channel();
        channel.setId("5b8f2c1e-3a4d-4e6f-9b7a-1c2d3e4f5a6b");   // fixed id: re-import updates the same channel
        channel.setName("DICOM Gateway Listener");
        channel.setDescription("Receives DICOM (C-ECHO/C-STORE) and forwards each instance to the gateway app.");
        channel.setRevision(0);
        channel.setNextMetaDataId(2);
        // Default scripts as the Administrator creates them. An empty preprocessor would turn every message into "undefined".
        channel.setPreprocessingScript("// Modify the message variable below to pre process data\nreturn message;");
        channel.setPostprocessingScript("// This script executes once after a message has been processed\nreturn;");
        channel.setDeployScript("// This script executes once when the channel is deployed\nreturn;");
        channel.setUndeployScript("// This script executes once when the channel is undeployed\nreturn;");
        channel.setSourceConnector(source);
        channel.addDestination(dest);

        System.out.println(ObjectXMLSerializer.getInstance().serialize(channel));
    }

    /**
     * The HTTP Sender queues every response >= 400 and retries it forever. A 400 from the gateway app means
     * "this data can never be stored" (the app keeps a copy in its rejected/ folder), so retrying it is a
     * poison-message loop. This response transformer ends such a message as ERROR after one attempt.
     * Everything else that fails (5xx, no connection) stays QUEUED and is retried.
     */
    private static Transformer stopRetryOn400() {
        JavaScriptStep step = new JavaScriptStep();
        step.setName("Do not retry data the gateway rejected (HTTP 400)");
        step.setSequenceNumber("0");
        step.setEnabled(true);
        step.setScript("""
                // responseStatusLine is set by the HTTP Sender, e.g. "HTTP/1.1 400 "
                var statusCode = String($('responseStatusLine')).split(' ')[1];
                if (statusCode == '400') {
                    responseStatus = ERROR;
                    responseStatusMessage = 'Gateway rejected the instance as unusable DICOM (HTTP 400); not retried.';
                }""");

        Transformer t = new Transformer();
        t.setInboundDataType("RAW");    // the response is the app's JSON, not DICOM
        t.setOutboundDataType("RAW");
        t.setInboundProperties(new RawDataTypeProperties());
        t.setOutboundProperties(new RawDataTypeProperties());
        t.setElements(new ArrayList<>(List.of(step)));
        return t;
    }

    private static Transformer dicomTransformer() {
        Transformer t = new Transformer();
        t.setInboundDataType("DICOM");
        t.setOutboundDataType("DICOM");
        t.setInboundProperties(new DICOMDataTypeProperties());
        t.setOutboundProperties(new DICOMDataTypeProperties());
        return t;
    }
}
