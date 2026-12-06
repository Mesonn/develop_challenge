package io.github.mesonn.dicomgateway.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import io.github.mesonn.dicomgateway.bridgelink.BridgeLinkClient;
import io.github.mesonn.dicomgateway.pull.PacsClient;
import io.github.mesonn.dicomgateway.pull.PacsException;
import io.github.mesonn.dicomgateway.settings.GatewaySettingsStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** The page in the real application context; only BridgeLink and the PACS are replaced by mocks. */
@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD) // the store keeps settings in memory
class SettingsControllerTest {

    @TempDir
    static Path storage;

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) {
        registry.add("gateway.storage.directory", () -> storage.toString());
    }

    @Autowired
    MockMvc mvc;

    @MockitoBean
    BridgeLinkClient bridgeLink;

    @MockitoBean
    PacsClient pacs;

    /** The data folder is shared by the class; the next test's new context must not find saved settings. */
    @AfterEach
    void forgetSavedSettings() throws Exception {
        Files.deleteIfExists(storage.resolve("settings.properties"));
    }

    MockHttpServletRequestBuilder form(String aeTitle, String pacsPort) {
        return post("/settings")
                .param(GatewaySettingsStore.AE_TITLE, aeTitle)
                .param(GatewaySettingsStore.DICOM_PORT, "11112")
                .param(GatewaySettingsStore.ALLOWED_AE_TITLES, "ORTHANC,OTHER_PACS")
                .param(GatewaySettingsStore.INGEST_URL, "http://host.docker.internal:8080/api/instances")
                .param(GatewaySettingsStore.PULL_ENABLED, "true")
                .param(GatewaySettingsStore.PULL_INTERVAL, "1m")
                .param(GatewaySettingsStore.PACS_AE_TITLE, "ORTHANC")
                .param(GatewaySettingsStore.PACS_HOST, "localhost")
                .param(GatewaySettingsStore.PACS_PORT, pacsPort)
                .param(GatewaySettingsStore.STUDY_DATE_FROM, "2000-01-01")
                .param(GatewaySettingsStore.STUDY_DATE_TO, "")
                .param(GatewaySettingsStore.MODALITIES, "");
    }

    @Test
    void thePageShowsTheCurrentSettings() throws Exception {
        mvc.perform(get("/"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("value=\"DMSGATEWAY\""),
                        org.hamcrest.Matchers.containsString("value=\"ORTHANC\""),
                        org.hamcrest.Matchers.containsString("Save and deploy to BridgeLink"))));
    }

    @Test
    void saveAndDeployStoresTheSettingsAndDeploysTheChannel() throws Exception {
        when(bridgeLink.deploy(any())).thenReturn("STARTED");

        mvc.perform(form("NEWGATEWAY", "4242").param("action", "deploy"))
                .andExpect(redirectedUrl("/"))
                .andExpect(flash().attribute("info", List.of("Deploy: Channel STARTED: AE NEWGATEWAY on port 11112, "
                        + "allowed senders ORTHANC,OTHER_PACS, forwarding to http://host.docker.internal:8080/api/instances")));

        verify(bridgeLink).deploy(argThat(channel -> channel.aeTitle().equals("NEWGATEWAY")
                && channel.allowedAeTitles().equals(List.of("ORTHANC", "OTHER_PACS"))));
        assertThat(Files.readString(storage.resolve("settings.properties")))
                .contains("gateway.channel.ae-title=NEWGATEWAY", "gateway.pull.enabled=true");
        mvc.perform(get("/")).andExpect(content().string(org.hamcrest.Matchers.containsString("value=\"NEWGATEWAY\"")));
    }

    @Test
    void invalidInputShowsTheProblemKeepsTheTypedValuesAndSavesNothing() throws Exception {
        mvc.perform(form("NEWGATEWAY", "abc").param("action", "deploy"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("gateway.pull.pacs.port: cannot read &#39;abc&#39;"),
                        org.hamcrest.Matchers.containsString("value=\"NEWGATEWAY\""))));

        verify(bridgeLink, never()).deploy(any());
        assertThat(storage.resolve("settings.properties")).doesNotExist();
    }

    @Test
    void echoFailureIsShownOnThePage() throws Exception {
        doThrow(new PacsException("No association with ORTHANC@localhost:4242 as DMSGATEWAY: Connection refused"))
                .when(pacs).echo(any());

        mvc.perform(post("/pull/echo"))
                .andExpect(redirectedUrl("/"))
                .andExpect(flash().attribute("errors", List.of(
                        "C-ECHO failed: No association with ORTHANC@localhost:4242 as DMSGATEWAY: Connection refused")));
    }
}
