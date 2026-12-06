package io.github.mesonn.dicomgateway;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest
class DicomDmsGatewayApplicationTests {

	/** Not ./data: a running gateway holds the lock on its registry database there. */
	@TempDir
	static Path storage;

	@DynamicPropertySource
	static void storage(DynamicPropertyRegistry registry) {
		registry.add("gateway.storage.directory", storage::toString);
	}

	@Test
	void contextLoads() {
	}

}
