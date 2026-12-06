package io.github.mesonn.dicomgateway.registry;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/** Runs against a real (in-memory) H2 database, so the table mapping and the query are tested too. */
@DataJpaTest
@Import({ArchiveRegistry.class, ArchiveRegistryTest.Config.class})
class ArchiveRegistryTest {

    private static final String STUDY = "1.2.826.0.1.3680043.2.1125.1.1";

    @TestConfiguration
    static class Config {
        @Bean
        Clock clock() {
            return Clock.systemUTC();
        }
    }

    @Autowired
    ArchiveRegistry registry;

    @Test
    void unknownStudyHasNoDocumentsAndNoArchivedInstances() {
        assertThat(registry.isArchived(STUDY + ".1.1")).isFalse();
        assertThat(registry.documentIds(STUDY)).isEmpty();
        assertThat(registry.archivedInstanceCount(STUDY)).isZero();
    }

    @Test
    void recordedInstancesAreKnownWithTheirDocument() {
        registry.recordArchived(STUDY, List.of(STUDY + ".1.1", STUDY + ".1.2"), "D4711");

        assertThat(registry.isArchived(STUDY + ".1.1")).isTrue();
        assertThat(registry.isArchived(STUDY + ".1.3")).isFalse();
        assertThat(registry.documentIds(STUDY)).containsExactly("D4711");
        assertThat(registry.archivedInstanceCount(STUDY)).isEqualTo(2);
    }

    @Test
    void supplementAddsASecondDocumentToTheStudy() {
        registry.recordArchived(STUDY, List.of(STUDY + ".1.1", STUDY + ".1.2"), "D4711");
        registry.recordArchived(STUDY, List.of(STUDY + ".1.3"), "D4712");

        assertThat(registry.documentIds(STUDY)).containsExactly("D4711", "D4712");
        assertThat(registry.archivedInstanceCount(STUDY)).isEqualTo(3);
        assertThat(registry.documentIds("1.2.3")).as("other studies are not affected").isEmpty();
    }

    @Test
    void recordingTheSameInstanceAgainDoesNotFail() {
        registry.recordArchived(STUDY, List.of(STUDY + ".1.1"), "D4711");
        registry.recordArchived(STUDY, List.of(STUDY + ".1.1"), "D4711");

        assertThat(registry.archivedInstanceCount(STUDY)).isEqualTo(1);
    }
}
