package io.github.mesonn.dicomgateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The bundled BridgeLink's admin API ({@code gateway.bridgelink.*}). Only from the environment (.env), never from
 * the UI: the password is a secret, so it is neither shown nor saved nor logged.
 *
 * @param url                         admin API base URL
 * @param username                    admin user
 * @param password                    its password; on a brand-new BridgeLink the default admin/admin is replaced by it
 * @param trustSelfSignedCertificate  accept BridgeLink's self-signed certificate (like curl -k). Fine for the bundled
 *                                    local instance; with a real certificate set it to false.
 */
@ConfigurationProperties("gateway.bridgelink")
public record BridgeLinkProperties(
        @DefaultValue("https://localhost:8443") String url,
        @DefaultValue("admin") String username,
        String password,
        @DefaultValue("true") boolean trustSelfSignedCertificate) {

    public boolean hasPassword() {
        return password != null && !password.isBlank();
    }

    @Override
    public String toString() { // never print the password
        return "BridgeLink[url=" + url + ", username=" + username + ", password=" + (hasPassword() ? "***" : "not set")
                + ", trustSelfSignedCertificate=" + trustSelfSignedCertificate + "]";
    }
}
