package io.github.mesonn.dicomgateway.config;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.validation.annotation.Validated;

/**
 * Part B, Pull ({@code gateway.pull.*}): the gateway asks the PACS for studies and has them sent to itself.
 * Invalid values stop the application at startup with a message naming the property.
 *
 * @param enabled       pull at all (off by default, so a push-only setup never queries the PACS)
 * @param interval      time between two rounds (C-ECHO, C-FIND, C-MOVE)
 * @param pacs          the PACS we query
 * @param aeTitle       our own AE title: calling AE of the queries and the C-MOVE destination, i.e. the BridgeLink
 *                      listener from Part A. That is how pulled images take the same path into the DMS as pushed ones.
 * @param studyDateFrom first study date to query (empty: no lower limit)
 * @param studyDateTo   last study date to query (empty: no upper limit)
 * @param modalities    only studies containing one of these modalities, e.g. CT (empty: all)
 */
@Validated
@ConfigurationProperties("gateway.pull")
public record PullProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("5m") @NotNull Duration interval,
        @DefaultValue @Valid @NotNull Pacs pacs,
        @DefaultValue("DMSGATEWAY") @NotBlank @Pattern(regexp = AE_TITLE, message = AE_TITLE_RULE) String aeTitle,
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate studyDateFrom,
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate studyDateTo,
        @DefaultValue List<@Pattern(regexp = "[A-Z0-9_]{1,16}", message = "modality: upper case code like CT") String> modalities) {

    /** DICOM AE title: 1 to 16 printable characters, no backslash (PS3.5, VR AE). */
    static final String AE_TITLE = "[ -\\[\\]-~]{1,16}";
    static final String AE_TITLE_RULE = "AE title: 1 to 16 characters, no backslash";

    /**
     * @param aeTitle the PACS's AE title (the called AE)
     * @param host    host name or IP address
     * @param port    DICOM port
     */
    public record Pacs(
            @DefaultValue("ORTHANC") @NotBlank @Pattern(regexp = AE_TITLE, message = AE_TITLE_RULE) String aeTitle,
            @DefaultValue("localhost") @NotBlank String host,
            @DefaultValue("4242") @Min(1) @Max(65535) int port) {

        @Override
        public String toString() {
            return aeTitle + "@" + host + ":" + port;
        }
    }

    @AssertTrue(message = "study-date-from must not be after study-date-to")
    public boolean isDateRangeValid() {
        return studyDateFrom == null || studyDateTo == null || !studyDateFrom.isAfter(studyDateTo);
    }

    @AssertTrue(message = "interval must be at least 10 seconds")
    public boolean isIntervalValid() {
        return interval == null || interval.toSeconds() >= 10;
    }
}
