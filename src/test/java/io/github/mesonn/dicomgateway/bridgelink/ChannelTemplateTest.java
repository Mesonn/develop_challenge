package io.github.mesonn.dicomgateway.bridgelink;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import javax.xml.parsers.DocumentBuilderFactory;

import io.github.mesonn.dicomgateway.config.ChannelProperties;
import org.junit.jupiter.api.Test;

class ChannelTemplateTest {

    ChannelTemplate template = new ChannelTemplate(); // loaded from the classpath, i.e. from inside the jar

    @Test
    void fillsOurAeTitlePortAndIngestUrlIntoTheShippedChannel() {
        String xml = template.fill(new ChannelProperties("MYGATEWAY", 104, List.of("ORTHANC"),
                "http://gateway:8080/api/instances"));

        assertThat(xml).contains("<id>" + ChannelTemplate.CHANNEL_ID + "</id>", "<port>104</port>",
                "<applicationEntity>MYGATEWAY</applicationEntity>", "<host>http://gateway:8080/api/instances</host>");
        assertThat(xml).doesNotContain("{{");
    }

    @Test
    void valuesAreXmlEscapedSoTheChannelStaysValidXml() throws Exception {
        String xml = template.fill(new ChannelProperties("A&B", 11112, List.of("ORTHANC"),
                "http://gateway:8080/api/instances?source=bridgelink&format=raw"));

        assertThat(xml).contains("<applicationEntity>A&amp;B</applicationEntity>", "?source=bridgelink&amp;format=raw");
        DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8))); // throws if not well-formed
    }
}
