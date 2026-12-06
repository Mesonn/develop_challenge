package io.github.mesonn.dicomgateway.settings;

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import io.github.mesonn.dicomgateway.config.ChannelProperties;
import io.github.mesonn.dicomgateway.config.PullProperties;
import io.github.mesonn.dicomgateway.config.StorageProperties;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.stereotype.Component;

/**
 * The settings the UI can change, kept in {@code data/settings.properties}.
 *
 * Rule: once saved in the UI, the file is the configuration for these settings; environment variables and
 * application.yml only give the first defaults (delete the file to go back to them). The file is read with Spring's
 * own binder and validated with the same rules as at startup, so a value that the UI accepts also starts, and the
 * file stays readable and editable by hand. Pull settings apply in the next round; channel settings when the channel
 * is deployed.
 */
@Component
public class GatewaySettingsStore {

    private static final Logger log = LoggerFactory.getLogger(GatewaySettingsStore.class);

    // The keys are the application.yml names, so the form, the file and the documentation use one vocabulary.
    public static final String AE_TITLE = "gateway.channel.ae-title";
    public static final String DICOM_PORT = "gateway.channel.dicom-port";
    public static final String ALLOWED_AE_TITLES = "gateway.channel.allowed-ae-titles";
    public static final String INGEST_URL = "gateway.channel.ingest-url";
    public static final String PULL_ENABLED = "gateway.pull.enabled";
    public static final String PULL_INTERVAL = "gateway.pull.interval";
    public static final String PACS_AE_TITLE = "gateway.pull.pacs.ae-title";
    public static final String PACS_HOST = "gateway.pull.pacs.host";
    public static final String PACS_PORT = "gateway.pull.pacs.port";
    public static final String STUDY_DATE_FROM = "gateway.pull.study-date-from";
    public static final String STUDY_DATE_TO = "gateway.pull.study-date-to";
    public static final String MODALITIES = "gateway.pull.modalities";
    public static final List<String> KEYS = List.of(AE_TITLE, DICOM_PORT, ALLOWED_AE_TITLES, INGEST_URL,
            PULL_ENABLED, PULL_INTERVAL, PACS_AE_TITLE, PACS_HOST, PACS_PORT, STUDY_DATE_FROM, STUDY_DATE_TO, MODALITIES);

    private final Path file;
    private final Validator validator;
    private volatile GatewaySettings current;

    public GatewaySettingsStore(StorageProperties storage, ChannelProperties channel, PullProperties pull,
                                Validator validator) {
        this.file = storage.directory().resolve("settings.properties");
        this.validator = validator;
        if (Files.exists(file)) {
            // A key missing in the file (edited by hand) keeps its default. Invalid file → the application does not
            // start, with the problems in the message (like an invalid application.yml).
            Map<String, String> values = values(new GatewaySettings(channel, pull));
            values.putAll(read(file));
            this.current = parse(values);
            log.info("Settings from {} (saved in the UI)", file);
        } else {
            this.current = new GatewaySettings(channel, pull);
        }
    }

    public GatewaySettings current() {
        return current;
    }

    public Path file() {
        return file;
    }

    /**
     * Checks the values from the form and, only if all are valid, saves them and makes them current.
     *
     * @throws InvalidSettingsException listing every problem; nothing is saved then
     */
    public GatewaySettings save(Map<String, String> values) {
        GatewaySettings settings = parse(values);
        write(values(settings));
        current = settings;
        log.info("Settings saved to {}: channel {}:{} allowed {}, pull {} every {} from {}", file,
                settings.channel().aeTitle(), settings.channel().dicomPort(), settings.channel().allowedAeTitles(),
                settings.pull().enabled() ? "on" : "off", format(settings.pull().interval()), settings.pull().pacs());
        return settings;
    }

    /** The settings as text, keyed like application.yml: what the form shows and the file holds. */
    public static Map<String, String> values(GatewaySettings settings) {
        ChannelProperties channel = settings.channel();
        PullProperties pull = settings.pull();
        Map<String, String> values = new LinkedHashMap<>();
        values.put(AE_TITLE, channel.aeTitle());
        values.put(DICOM_PORT, String.valueOf(channel.dicomPort()));
        values.put(ALLOWED_AE_TITLES, String.join(",", channel.allowedAeTitles()));
        values.put(INGEST_URL, channel.ingestUrl());
        values.put(PULL_ENABLED, String.valueOf(pull.enabled()));
        values.put(PULL_INTERVAL, format(pull.interval()));
        values.put(PACS_AE_TITLE, pull.pacs().aeTitle());
        values.put(PACS_HOST, pull.pacs().host());
        values.put(PACS_PORT, String.valueOf(pull.pacs().port()));
        values.put(STUDY_DATE_FROM, text(pull.studyDateFrom()));
        values.put(STUDY_DATE_TO, text(pull.studyDateTo()));
        values.put(MODALITIES, String.join(",", pull.modalities()));
        return values;
    }

    /** Binds and validates like Spring does at startup; collects every problem instead of stopping at the first. */
    GatewaySettings parse(Map<String, String> values) {
        Map<String, String> source = new LinkedHashMap<>();
        for (String key : KEYS) {
            source.put(key, values.getOrDefault(key, "").trim());
        }
        source.put("gateway.pull.ae-title", source.get(AE_TITLE)); // one AE title for listener and C-MOVE destination
        Binder binder = new Binder(new MapConfigurationPropertySource(source));
        List<String> problems = new ArrayList<>();
        ChannelProperties channel = bind(binder, "gateway.channel", ChannelProperties.class, problems);
        PullProperties pull = bind(binder, "gateway.pull", PullProperties.class, problems);
        if (problems.isEmpty()) {
            problems.addAll(violations("gateway.channel", channel));
            problems.addAll(violations("gateway.pull", pull));
        }
        if (!problems.isEmpty()) {
            throw new InvalidSettingsException(problems);
        }
        return new GatewaySettings(channel, pull);
    }

    private static <T> T bind(Binder binder, String prefix, Class<T> type, List<String> problems) {
        try {
            return binder.bindOrCreate(prefix, type);
        } catch (BindException e) { // a value that cannot be converted, e.g. "abc" as a port
            problems.add(e.getProperty() != null
                    ? e.getProperty().getName() + ": cannot read '" + e.getProperty().getValue() + "'"
                    : prefix + ": " + e.getMessage());
            return null;
        }
    }

    private <T> List<String> violations(String prefix, T settings) {
        List<String> problems = new ArrayList<>();
        for (ConstraintViolation<T> violation : validator.validate(settings)) {
            problems.add(prefix + "." + violation.getPropertyPath() + ": " + violation.getMessage());
        }
        problems.sort(null);
        return problems;
    }

    private static Map<String, String> read(Path file) {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            properties.load(reader);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + file, e);
        }
        Map<String, String> values = new LinkedHashMap<>();
        properties.stringPropertyNames().forEach(key -> values.put(key, properties.getProperty(key)));
        return values;
    }

    /** Write to a temporary file, then rename: a crash never leaves a half-written settings file. */
    private void write(Map<String, String> values) {
        StringBuilder text = new StringBuilder("# Saved by the gateway UI. Delete this file to go back to the "
                + "application.yml / environment defaults.\n");
        values.forEach((key, value) -> text.append(key).append('=').append(value.replace("\\", "\\\\")).append('\n'));
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, text, StandardCharsets.UTF_8);
            Files.move(tmp, file, ATOMIC_MOVE, REPLACE_EXISTING);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write " + file, e);
        }
    }

    /** 300 s → "5m", 3600 s → "1h", 90 s → "90s": the short form application.yml uses. */
    static String format(Duration duration) {
        long seconds = duration.toSeconds();
        if (seconds > 0 && seconds % 3600 == 0) {
            return seconds / 3600 + "h";
        }
        if (seconds > 0 && seconds % 60 == 0) {
            return seconds / 60 + "m";
        }
        return seconds + "s";
    }

    private static String text(LocalDate date) {
        return date == null ? "" : date.toString();
    }
}
