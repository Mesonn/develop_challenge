package io.github.mesonn.dicomgateway.bridgelink;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.mesonn.dicomgateway.config.BridgeLinkProperties;
import io.github.mesonn.dicomgateway.config.ChannelProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

/**
 * Configures and deploys our channel on BridgeLink through its REST API: the same calls, in the same order, as
 * {@code scripts/setup-bridgelink.sh} (which stays as the by-hand and debugging path).
 *
 * <ol>
 *   <li>log in (a brand-new BridgeLink only accepts admin/admin, and only to replace the password)</li>
 *   <li>register our calling-AE whitelist extension</li>
 *   <li>set the allowed calling AE titles (BridgeLink's configuration map)</li>
 *   <li>import the filled channel template, replacing the previous version</li>
 *   <li>deploy it and check that it is STARTED</li>
 * </ol>
 * Every call replaces state, so deploying twice is safe.
 */
public class BridgeLinkClient {

    private static final Logger log = LoggerFactory.getLogger(BridgeLinkClient.class);
    private static final Pattern LOGIN_STATUS = Pattern.compile("<status>([A-Z_]+)</status>");
    private static final Pattern LIST_ENTRY = Pattern.compile("<string>([^<]*)</string>");
    private static final Pattern STATE = Pattern.compile("\"state\"\\s*:\\s*\"([A-Z_]+)\"");
    private static final String EXTENSION = "<properties><property name=\"dicomConfigurationClass\">"
            + "io.github.mesonn.bridgelink.AllowedCallingAeDicomConfiguration</property></properties>";

    private final RestClient http;
    private final BridgeLinkProperties properties;
    private final ChannelTemplate template;

    public BridgeLinkClient(BridgeLinkProperties properties, ChannelTemplate template, RestClient.Builder builder) {
        this.properties = properties;
        this.template = template;
        // The header is BridgeLink's CSRF protection; the API rejects calls without it.
        this.http = builder.baseUrl(properties.url() + "/api")
                .defaultHeader("X-Requested-With", "OpenAPI")
                .build();
    }

    /** @return the channel state after the deploy (STARTED) */
    public String deploy(ChannelProperties channel) {
        if (!properties.hasPassword()) {
            throw new BridgeLinkException("BRIDGELINK_PASSWORD is not set: start the app with the .env loaded "
                    + "(set -a; . ./.env; set +a)");
        }
        try {
            String session = login();
            String allowed = String.join(",", channel.allowedAeTitles());
            put(session, "register the calling-AE whitelist extension", "/extensions/DICOM/properties", EXTENSION);
            put(session, "set the allowed calling AE titles", "/server/configurationMap", configurationMap(allowed));
            String channelXml = template.fill(channel);
            expect(200, "import the channel", http.put()
                    .uri("/channels/{id}?override=true", ChannelTemplate.CHANNEL_ID)
                    .header(HttpHeaders.COOKIE, session)
                    .contentType(MediaType.APPLICATION_XML)
                    .body(channelXml));
            expect(204, "deploy the channel", http.post()
                    .uri("/channels/{id}/_deploy", ChannelTemplate.CHANNEL_ID)
                    .header(HttpHeaders.COOKIE, session));
            String state = channelState(session);
            if (!"STARTED".equals(state)) {
                throw new BridgeLinkException("Channel deployed but its state is " + state + ", not STARTED. "
                        + "Port " + channel.dicomPort() + " in use or not published by docker compose?");
            }
            log.info("BridgeLink: channel deployed as {} on port {}, allowed {}, forwarding to {} → {}",
                    channel.aeTitle(), channel.dicomPort(), allowed, channel.ingestUrl(), state);
            return state;
        } catch (ResourceAccessException e) { // connection refused, timeout, TLS
            throw new BridgeLinkException("BridgeLink not reachable at " + properties.url() + ": "
                    + rootMessage(e) + ". Is it up and healthy (docker compose ps)?", e);
        }
    }

    /** @return the session cookie ("JSESSIONID=...") */
    private String login() {
        Login login = login(properties.username(), properties.password());
        if (!"SUCCESS".equals(login.status())) {
            Login firstStart = login("admin", "admin");
            if ("SUCCESS_GRACE_PERIOD".equals(firstStart.status())) {
                // Brand-new BridgeLink: admin/admin may only be used to set a new password.
                replaceDefaultPassword(firstStart.session());
                log.info("BridgeLink: default password admin/admin replaced by BRIDGELINK_PASSWORD");
                login = login(properties.username(), properties.password());
            }
        }
        if (!"SUCCESS".equals(login.status())) {
            String hint = "FAIL".equals(login.status())
                    ? "Wrong BRIDGELINK_USERNAME or BRIDGELINK_PASSWORD?"
                    : "Is BridgeLink up and healthy (docker compose ps)?";
            throw new BridgeLinkException("Login to " + properties.url() + " as " + properties.username()
                    + " failed (status " + login.status() + "). " + hint);
        }
        return login.session();
    }

    private record Login(String status, String session) {
    }

    /**
     * A password that breaks BridgeLink's policy is answered with 200 (not an error) and the broken rules as a list,
     * e.g. "Password must contain 1 uppercase letter(s)". The list never contains the password itself.
     */
    private void replaceDefaultPassword(String session) {
        String rejected = http.put().uri("/users/1/password")
                .header(HttpHeaders.COOKIE, session)
                .contentType(MediaType.TEXT_PLAIN)
                .accept(MediaType.APPLICATION_XML)
                .body(properties.password())
                .exchange((request, response) -> {
                    int status = response.getStatusCode().value();
                    if (status == 204) {
                        return "";
                    }
                    List<String> rules = LIST_ENTRY.matcher(body(response.getBody().readAllBytes())).results()
                            .map(match -> match.group(1)).toList();
                    return rules.isEmpty() ? "HTTP " + status : String.join("; ", rules);
                });
        if (!rejected.isEmpty()) {
            throw new BridgeLinkException("BridgeLink rejected BRIDGELINK_PASSWORD as its new password: " + rejected
                    + ". Choose another one in .env and start the app again.");
        }
    }

    /** BridgeLink answers a wrong password with 401 and the reason in the body, so the body is read in any case. */
    private Login login(String username, String password) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("username", username);
        form.add("password", password);
        return http.post().uri("/users/_login")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .exchange((request, response) -> {
                    Matcher status = LOGIN_STATUS.matcher(body(response.getBody().readAllBytes()));
                    return new Login(status.find() ? status.group(1) : "HTTP " + response.getStatusCode().value(),
                            sessionCookie(response.getHeaders()));
                });
    }

    private static String sessionCookie(HttpHeaders headers) {
        List<String> cookies = headers.getOrEmpty(HttpHeaders.SET_COOKIE);
        return cookies.stream()
                .map(cookie -> cookie.split(";", 2)[0])
                .filter(cookie -> cookie.startsWith("JSESSIONID="))
                .findFirst().orElse("");
    }

    private void put(String session, String step, String path, String xml) {
        expect(204, step, http.put().uri(path)
                .header(HttpHeaders.COOKIE, session)
                .contentType(MediaType.APPLICATION_XML)
                .body(xml));
    }

    private static void expect(int wanted, String step, RestClient.RequestHeadersSpec<?> request) {
        int got = request.exchange((req, response) -> response.getStatusCode().value());
        if (got != wanted) {
            throw new BridgeLinkException("BridgeLink step '" + step + "' failed: HTTP " + got + ", expected " + wanted);
        }
        log.debug("BridgeLink: {} (HTTP {})", step, got);
    }

    /** The status JSON has three "state" fields (channel, source, destination); the first is the channel's. */
    private String channelState(String session) {
        String json = http.get().uri("/channels/{id}/status", ChannelTemplate.CHANNEL_ID)
                .header(HttpHeaders.COOKIE, session)
                .accept(MediaType.APPLICATION_JSON)
                .exchange((request, response) -> body(response.getBody().readAllBytes()));
        Matcher state = STATE.matcher(json);
        return state.find() ? state.group(1) : "unknown";
    }

    /** Replaces BridgeLink's whole configuration map, which the gateway owns. */
    static String configurationMap(String allowedAeTitles) {
        return "<map><entry><string>gateway.allowedCallingAeTitles</string>"
                + "<com.mirth.connect.util.ConfigurationProperty><value>" + ChannelTemplate.xmlEscape(allowedAeTitles)
                + "</value><comment>set by the DICOM DMS gateway</comment></com.mirth.connect.util.ConfigurationProperty>"
                + "</entry></map>";
    }

    private static String body(byte[] bytes) {
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static String rootMessage(Throwable e) {
        Throwable root = e;
        while (root.getCause() != null) {
            root = root.getCause();
        }
        return root.getMessage() == null ? "connection failed (" + root.getClass().getSimpleName() + ")" : root.getMessage();
    }
}
