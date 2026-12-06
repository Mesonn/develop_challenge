package io.github.mesonn.dicomgateway.dms;

import java.net.http.HttpClient;
import java.time.Duration;

import io.github.mesonn.dicomgateway.config.DmsProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
class DmsConfig {

    private static final Logger log = LoggerFactory.getLogger(DmsConfig.class);

    @Bean
    DmsClient dmsClient(DmsProperties properties) {
        // Java's own HTTP client; HTTP/1.1 because the JDK would otherwise try an "h2c" upgrade on plain http.
        HttpClient httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofMinutes(2));
        log.info("DMS: {}", properties);
        return new DmsClient(properties, RestClient.builder().requestFactory(requestFactory));
    }
}
