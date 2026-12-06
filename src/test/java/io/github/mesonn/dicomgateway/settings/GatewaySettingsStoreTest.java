package io.github.mesonn.dicomgateway.settings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import io.github.mesonn.dicomgateway.config.ChannelProperties;
import io.github.mesonn.dicomgateway.config.PullProperties;
import io.github.mesonn.dicomgateway.config.StorageProperties;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GatewaySettingsStoreTest {

    static final Validator VALIDATOR = Validation.buildDefaultValidatorFactory().getValidator();
    static final ChannelProperties CHANNEL = new ChannelProperties("DMSGATEWAY", 11112, List.of("ORTHANC"),
            "http://host.docker.internal:8080/api/instances");
    static final PullProperties PULL = new PullProperties(false, Duration.ofMinutes(5),
            new PullProperties.Pacs("ORTHANC", "localhost", 4242), "DMSGATEWAY", LocalDate.of(2000, 1, 1), null,
            List.of());

    @TempDir
    Path data;

    GatewaySettingsStore store() {
        return new GatewaySettingsStore(new StorageProperties(data), CHANNEL, PULL, VALIDATOR);
    }

    Map<String, String> form(String key, String value) {
        Map<String, String> values = GatewaySettingsStore.values(new GatewaySettings(CHANNEL, PULL));
        values.put(key, value);
        return values;
    }

    @Test
    void withoutASavedFileTheEnvironmentDefaultsApply() {
        assertThat(store().current()).isEqualTo(new GatewaySettings(CHANNEL, PULL));
    }

    @Test
    void savedSettingsWinAfterARestart() {
        Map<String, String> values = form(GatewaySettingsStore.PULL_ENABLED, "true");
        values.put(GatewaySettingsStore.PULL_INTERVAL, "1m");
        values.put(GatewaySettingsStore.ALLOWED_AE_TITLES, "ORTHANC, OTHER_PACS");
        values.put(GatewaySettingsStore.MODALITIES, "CT,DX");
        store().save(values);

        GatewaySettings afterRestart = store().current(); // a new store reads the file

        assertThat(afterRestart.pull().enabled()).isTrue();
        assertThat(afterRestart.pull().interval()).isEqualTo(Duration.ofMinutes(1));
        assertThat(afterRestart.pull().modalities()).containsExactly("CT", "DX");
        assertThat(afterRestart.channel().allowedAeTitles()).containsExactly("ORTHANC", "OTHER_PACS");
        assertThat(data.resolve("settings.properties")).content().contains("gateway.pull.interval=1m");
    }

    @Test
    void theCMoveDestinationFollowsOurAeTitle() {
        GatewaySettings saved = store().save(form(GatewaySettingsStore.AE_TITLE, "NEWGATEWAY"));

        assertThat(saved.channel().aeTitle()).isEqualTo("NEWGATEWAY");
        assertThat(saved.pull().aeTitle()).isEqualTo("NEWGATEWAY");
    }

    @Test
    void invalidValuesAreAllReportedAndNothingIsSaved() {
        GatewaySettingsStore store = store();
        Map<String, String> values = form(GatewaySettingsStore.PACS_AE_TITLE, "ORTHANC_IS_TOO_LONG");
        values.put(GatewaySettingsStore.STUDY_DATE_FROM, "2001-01-01");
        values.put(GatewaySettingsStore.STUDY_DATE_TO, "2000-01-01");
        values.put(GatewaySettingsStore.INGEST_URL, "not a url");

        assertThatThrownBy(() -> store.save(values))
                .isInstanceOfSatisfying(InvalidSettingsException.class, e -> assertThat(e.problems())
                        .hasSize(3)
                        .anySatisfy(problem -> assertThat(problem).contains("AE title: 1 to 16 characters"))
                        .anySatisfy(problem -> assertThat(problem).contains("study-date-from must not be after"))
                        .anySatisfy(problem -> assertThat(problem).contains("ingest URL")));
        assertThat(data.resolve("settings.properties")).doesNotExist();
        assertThat(store.current().pull()).isEqualTo(PULL);
    }

    @Test
    void textThatIsNoNumberIsReportedWithTheField() {
        assertThatThrownBy(() -> store().save(form(GatewaySettingsStore.PACS_PORT, "abc")))
                .isInstanceOfSatisfying(InvalidSettingsException.class, e -> assertThat(e.problems())
                        .containsExactly("gateway.pull.pacs.port: cannot read 'abc'"));
    }

    @Test
    void anInvalidFileStopsTheStartLikeAnInvalidApplicationYml() throws Exception {
        Files.writeString(data.resolve("settings.properties"), "gateway.channel.dicom-port=99999\n");

        assertThatThrownBy(this::store).isInstanceOf(InvalidSettingsException.class)
                .hasMessageContaining("gateway.channel.dicomPort");
    }

    @Test
    void durationsAreShownInTheShortForm() {
        assertThat(GatewaySettingsStore.format(Duration.ofMinutes(5))).isEqualTo("5m");
        assertThat(GatewaySettingsStore.format(Duration.ofHours(1))).isEqualTo("1h");
        assertThat(GatewaySettingsStore.format(Duration.ofSeconds(90))).isEqualTo("90s");
    }
}
