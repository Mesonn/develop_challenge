package io.github.mesonn.dicomgateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class DicomDmsGatewayApplication {

	public static void main(String[] args) {
		SpringApplication.run(DicomDmsGatewayApplication.class, args);
	}

}
