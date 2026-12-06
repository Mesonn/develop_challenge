package io.github.mesonn.bridgelink;

import com.mirth.connect.connectors.dimse.DICOMReceiver;
import com.mirth.connect.connectors.dimse.DICOMReceiverProperties;
import com.mirth.connect.connectors.dimse.DefaultDICOMConfiguration;
import com.mirth.connect.server.controllers.ConfigurationController;
import java.lang.reflect.Field;
import java.util.Arrays;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.dcm4che2.net.NetworkApplicationEntity;
import org.dcm4che2.tool.dcmrcv.DcmRcv;
import org.dcm4che2.tool.dcmrcv.MirthDcmRcv;

/**
 * BridgeLink DICOM configuration hook that restricts which calling AE titles may open an association.
 *
 * <p>The stock DICOM Listener accepts associations from any calling AE title. The task requires
 * rejecting unknown senders at association level (A-ASSOCIATE-RJ "calling AE title not recognized"),
 * not just dropping their messages later in the channel, so the PACS gets a clear, standard error.
 *
 * <p>dcm4che2 supports this through {@link NetworkApplicationEntity#setPreferredCallingAETitle}: if set,
 * {@code negotiate()} rejects every other calling AE. DcmRcv keeps its AE in a private field, so we
 * read it via reflection (pinned to BridgeLink 26.9.0 / dcm4che 2.0.29).
 *
 * <p>Activated by the BridgeLink property {@code DICOM/dicomConfigurationClass}. The allowed list comes
 * from the configuration map key {@value #ALLOWED_KEY} (comma-separated), set by the gateway app on deploy.
 * An empty or missing list means "no restriction" and is logged as a warning.
 */
public class AllowedCallingAeDicomConfiguration extends DefaultDICOMConfiguration {

    public static final String ALLOWED_KEY = "gateway.allowedCallingAeTitles";

    private static final Logger LOG = LogManager.getLogger(AllowedCallingAeDicomConfiguration.class);

    @Override
    public void configureDcmRcv(MirthDcmRcv dcmrcv, DICOMReceiver connector, DICOMReceiverProperties props)
            throws Exception {
        super.configureDcmRcv(dcmrcv, connector, props);

        String raw = ConfigurationController.getInstance().getConfigurationMap().get(ALLOWED_KEY);
        String[] allowed = raw == null ? new String[0]
                : Arrays.stream(raw.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toArray(String[]::new);

        if (allowed.length == 0) {
            LOG.warn("No '{}' configured: accepting associations from ANY calling AE title", ALLOWED_KEY);
            return;
        }

        Field aeField = DcmRcv.class.getDeclaredField("ae");
        aeField.setAccessible(true);
        NetworkApplicationEntity ae = (NetworkApplicationEntity) aeField.get(dcmrcv);
        ae.setPreferredCallingAETitle(allowed);
        LOG.info("DICOM listener accepts associations only from calling AE titles {}", Arrays.toString(allowed));
    }
}
