package io.github.mesonn.dicomgateway.config;

import java.util.List;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * The pre-built BridgeLink channel ({@code gateway.channel.*}): our DICOM node. These values are filled into the
 * channel template and the allowed senders into BridgeLink's configuration map when the channel is deployed.
 *
 * @param aeTitle         our AE title (the PACS sends to it; also the C-MOVE destination of the pull)
 * @param dicomPort       DICOM port of the listener
 * @param allowedAeTitles calling AE titles that may open an association; all others are rejected
 * @param ingestUrl       where the channel posts each instance (this app, as seen from the BridgeLink container)
 */
@Validated
@ConfigurationProperties("gateway.channel")
public record ChannelProperties(
        @DefaultValue("DMSGATEWAY") @NotBlank
        @Pattern(regexp = PullProperties.AE_TITLE, message = PullProperties.AE_TITLE_RULE) String aeTitle,
        @DefaultValue("11112") @Min(1) @Max(65535) int dicomPort,
        @DefaultValue("ORTHANC") @NotEmpty(message = "allowed AE titles: at least one")
        List<@Pattern(regexp = PullProperties.AE_TITLE, message = PullProperties.AE_TITLE_RULE) String> allowedAeTitles,
        @DefaultValue("http://host.docker.internal:8080/api/instances")
        @Pattern(regexp = "https?://[^\\s<>\"]+", message = "ingest URL: http:// or https:// without spaces") String ingestUrl) {
}
