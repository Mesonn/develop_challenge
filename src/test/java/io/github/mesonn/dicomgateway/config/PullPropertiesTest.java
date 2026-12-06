package io.github.mesonn.dicomgateway.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/** Settings are bound like at startup; invalid values must stop the application with a clear message. */
class PullPropertiesTest {

    @Configuration
    @EnableConfigurationProperties(PullProperties.class)
    static class Config {
    }

    ApplicationContextRunner context = new ApplicationContextRunner().withUserConfiguration(Config.class);

    @Test
    void defaultsArePullOffAndOrthancOnLocalhost() {
        context.run(ctx -> {
            PullProperties pull = ctx.getBean(PullProperties.class);
            assertThat(pull.enabled()).isFalse();
            assertThat(pull.interval()).isEqualTo(Duration.ofMinutes(5));
            assertThat(pull.pacs()).hasToString("ORTHANC@localhost:4242");
            assertThat(pull.aeTitle()).isEqualTo("DMSGATEWAY");
            assertThat(pull.modalities()).isEmpty();
        });
    }

    @Test
    void datesAndModalitiesAreReadFromText() {
        context.withPropertyValues("gateway.pull.study-date-from=2000-01-01", "gateway.pull.study-date-to=",
                        "gateway.pull.modalities=CT,DX", "gateway.pull.interval=1m")
                .run(ctx -> {
                    PullProperties pull = ctx.getBean(PullProperties.class);
                    assertThat(pull.studyDateFrom()).isEqualTo(LocalDate.of(2000, 1, 1));
                    assertThat(pull.studyDateTo()).isNull();
                    assertThat(pull.modalities()).isEqualTo(List.of("CT", "DX"));
                    assertThat(pull.interval()).isEqualTo(Duration.ofMinutes(1));
                });
    }

    @Test
    void startDateAfterEndDateStopsTheStart() {
        context.withPropertyValues("gateway.pull.study-date-from=2001-01-01", "gateway.pull.study-date-to=2000-01-01")
                .run(ctx -> assertThat(ctx).getFailure().rootCause()
                        .hasMessageContaining("study-date-from must not be after study-date-to"));
    }

    @Test
    void tooLongAeTitleStopsTheStart() {
        context.withPropertyValues("gateway.pull.pacs.ae-title=ORTHANC_IS_TOO_LONG")
                .run(ctx -> assertThat(ctx).getFailure().rootCause()
                        .hasMessageContaining("AE title: 1 to 16 characters"));
    }

    @Test
    void lowerCaseModalityStopsTheStart() {
        context.withPropertyValues("gateway.pull.modalities=ct")
                .run(ctx -> assertThat(ctx).getFailure().rootCause().hasMessageContaining("modality"));
    }
}
