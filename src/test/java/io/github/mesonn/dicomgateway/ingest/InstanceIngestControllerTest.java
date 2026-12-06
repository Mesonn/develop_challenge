package io.github.mesonn.dicomgateway.ingest;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/** The HTTP contract with the BridgeLink channel. */
@SpringBootTest
@AutoConfigureMockMvc
class InstanceIngestControllerTest {

    private static final MediaType DICOM = MediaType.parseMediaType("application/dicom");

    @TempDir
    static Path storage;

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) {
        registry.add("gateway.storage.directory", storage::toString);
    }

    @Autowired
    MockMvc mvc;

    @Test
    void validInstanceIsAccepted() throws Exception {
        mvc.perform(post("/api/instances").contentType(DICOM).header("X-Calling-AET", "ORTHANC")
                        .content(DicomTestFiles.toBytes(DicomTestFiles.completeCt())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.studyInstanceUid").value(DicomTestFiles.STUDY_UID))
                .andExpect(jsonPath("$.sopInstanceUid").value(DicomTestFiles.SOP_UID))
                .andExpect(jsonPath("$.outcome").value("STORED"));
    }

    @Test
    void invalidDicomGets400WithReason() throws Exception {
        mvc.perform(post("/api/instances").contentType(DICOM).content("undefined"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").exists());
    }

    @Test
    void otherContentTypeGets415() throws Exception {
        mvc.perform(post("/api/instances").contentType(MediaType.TEXT_PLAIN).content("hello"))
                .andExpect(status().isUnsupportedMediaType());
    }
}
