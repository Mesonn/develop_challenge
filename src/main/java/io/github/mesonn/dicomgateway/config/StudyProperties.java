package io.github.mesonn.dicomgateway.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * When is a study complete? DICOM has no "end of study" message, so a study counts as complete when no new
 * instance has arrived for {@code quietPeriod}.
 *
 * @param quietPeriod   time without a new instance after which a study is archived
 * @param checkInterval how often the gateway looks for complete studies
 */
@ConfigurationProperties("gateway.study")
public record StudyProperties(
        @DefaultValue("60s") Duration quietPeriod,
        @DefaultValue("5s") Duration checkInterval) {
}
