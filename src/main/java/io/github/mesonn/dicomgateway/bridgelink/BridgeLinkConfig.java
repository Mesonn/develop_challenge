package io.github.mesonn.dicomgateway.bridgelink;

import java.net.Socket;
import java.net.http.HttpClient;
import java.security.GeneralSecurityException;
import java.security.cert.X509Certificate;
import java.time.Duration;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedTrustManager;

import io.github.mesonn.dicomgateway.config.BridgeLinkProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
class BridgeLinkConfig {

    private static final Logger log = LoggerFactory.getLogger(BridgeLinkConfig.class);

    @Bean
    BridgeLinkClient bridgeLinkClient(BridgeLinkProperties properties, ChannelTemplate template)
            throws GeneralSecurityException {
        HttpClient.Builder httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(10));
        if (properties.trustSelfSignedCertificate()) {
            httpClient.sslContext(trustingEveryCertificate());
        }
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient.build());
        requestFactory.setReadTimeout(Duration.ofMinutes(1)); // a deploy takes about a second
        log.info("{}", properties);
        return new BridgeLinkClient(properties, template, RestClient.builder().requestFactory(requestFactory));
    }

    /**
     * Accepts any certificate, like {@code curl -k}: the bundled BridgeLink creates a self-signed one on first start.
     * An {@link X509ExtendedTrustManager} also takes over the host name check, which the self-signed certificate
     * (issued to "mirth-connect", not "localhost") would fail. Only for the local instance; switched off with
     * {@code gateway.bridgelink.trust-self-signed-certificate=false}.
     */
    private static SSLContext trustingEveryCertificate() throws GeneralSecurityException {
        TrustManager trustAll = new X509ExtendedTrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] chain, String authType) { }
            @Override public void checkServerTrusted(X509Certificate[] chain, String authType) { }
            @Override public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket) { }
            @Override public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket) { }
            @Override public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine) { }
            @Override public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine) { }
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        };
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, new TrustManager[] {trustAll}, null);
        return context;
    }
}
