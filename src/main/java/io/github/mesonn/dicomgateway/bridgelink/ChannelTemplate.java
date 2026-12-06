package io.github.mesonn.dicomgateway.bridgelink;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

import io.github.mesonn.dicomgateway.config.ChannelProperties;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * The pre-built BridgeLink channel that ships inside the app: {@code bridgelink/channel/dicom-gateway-listener.xml}
 * (Maven copies it into the jar), with placeholders for our AE title, the DICOM port and the ingest URL.
 */
@Component
public class ChannelTemplate {

    static final String RESOURCE = "bridgelink/dicom-gateway-listener.xml";
    /** Fixed in the template, so a re-import replaces the same channel instead of adding a second one. */
    public static final String CHANNEL_ID = "5b8f2c1e-3a4d-4e6f-9b7a-1c2d3e4f5a6b";

    private final String template;

    public ChannelTemplate() {
        try {
            template = new ClassPathResource(RESOURCE).getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Channel template " + RESOURCE + " missing from the classpath", e);
        }
    }

    /** The channel XML for these settings. Values are XML-escaped, so a "&" in a URL cannot break the document. */
    public String fill(ChannelProperties channel) {
        String xml = template
                .replace("{{DICOM_PORT}}", String.valueOf(channel.dicomPort()))
                .replace("{{AE_TITLE}}", xmlEscape(channel.aeTitle()))
                .replace("{{INGEST_URL}}", xmlEscape(channel.ingestUrl()));
        if (xml.contains("{{")) {
            throw new IllegalStateException("Unfilled placeholder in " + RESOURCE);
        }
        return xml;
    }

    static String xmlEscape(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }
}
