package io.github.mesonn.dicomgateway.bridgelink;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.util.List;

import io.github.mesonn.dicomgateway.config.BridgeLinkProperties;
import io.github.mesonn.dicomgateway.config.ChannelProperties;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** Every call of the deploy, in order, with the headers BridgeLink requires; no BridgeLink needed. */
class BridgeLinkClientTest {

    static final String API = "https://bridgelink:8443/api";
    static final String PASSWORD = "Gateway-Pw-1";
    static final String CHANNEL_URL = API + "/channels/" + ChannelTemplate.CHANNEL_ID;
    static final ChannelProperties CHANNEL = new ChannelProperties("DMSGATEWAY", 11112, List.of("ORTHANC", "OTHER"),
            "http://host.docker.internal:8080/api/instances");

    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer bridgeLink = MockRestServiceServer.bindTo(builder).build();

    BridgeLinkClient client(String password) {
        return new BridgeLinkClient(new BridgeLinkProperties("https://bridgelink:8443", "admin", password, true),
                new ChannelTemplate(), builder);
    }

    void login(String password, HttpStatus status, String loginStatus, String session) {
        bridgeLink.expect(requestTo(API + "/users/_login"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("X-Requested-With", "OpenAPI"))
                .andExpect(content().string(containsString("password=" + password)))
                .andRespond(withStatus(status).contentType(MediaType.APPLICATION_XML)
                        .header(HttpHeaders.SET_COOKIE, "JSESSIONID=" + session + "; Path=/api; Secure")
                        .body("<com.mirth.connect.model.LoginStatus><status>" + loginStatus
                                + "</status></com.mirth.connect.model.LoginStatus>"));
    }

    void deploySteps(String session, String state) {
        String cookie = "JSESSIONID=" + session;
        bridgeLink.expect(requestTo(API + "/extensions/DICOM/properties"))
                .andExpect(method(HttpMethod.PUT)).andExpect(header(HttpHeaders.COOKIE, cookie))
                .andExpect(header("X-Requested-With", "OpenAPI"))
                .andExpect(content().string(containsString("AllowedCallingAeDicomConfiguration")))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));
        bridgeLink.expect(requestTo(API + "/server/configurationMap"))
                .andExpect(method(HttpMethod.PUT)).andExpect(header(HttpHeaders.COOKIE, cookie))
                .andExpect(content().string(containsString(
                        "<string>gateway.allowedCallingAeTitles</string><com.mirth.connect.util.ConfigurationProperty>"
                                + "<value>ORTHANC,OTHER</value>")))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));
        bridgeLink.expect(requestTo(CHANNEL_URL + "?override=true"))
                .andExpect(method(HttpMethod.PUT)).andExpect(header(HttpHeaders.COOKIE, cookie))
                .andExpect(content().string(containsString("<applicationEntity>DMSGATEWAY</applicationEntity>")))
                .andExpect(content().string(containsString("<port>11112</port>")))
                .andRespond(withSuccess("true", MediaType.APPLICATION_XML));
        bridgeLink.expect(requestTo(CHANNEL_URL + "/_deploy"))
                .andExpect(method(HttpMethod.POST)).andExpect(header(HttpHeaders.COOKIE, cookie))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));
        bridgeLink.expect(requestTo(CHANNEL_URL + "/status"))
                .andExpect(method(HttpMethod.GET)).andExpect(header(HttpHeaders.COOKIE, cookie))
                .andRespond(withSuccess("{\"dashboardStatus\":{\"channelId\":\"x\",\"state\":\"" + state
                        + "\",\"childStatuses\":[{\"state\":\"STARTED\"},{\"state\":\"STARTED\"}]}}",
                        MediaType.APPLICATION_JSON));
    }

    @Test
    void deployRunsTheSetupStepsInOrderWithTheSessionCookie() {
        login(PASSWORD, HttpStatus.OK, "SUCCESS", "abc");
        deploySteps("abc", "STARTED");

        assertThat(client(PASSWORD).deploy(CHANNEL)).isEqualTo("STARTED");
        bridgeLink.verify();
    }

    @Test
    void aBrandNewBridgeLinkGetsOurPasswordInsteadOfAdminAdmin() {
        login(PASSWORD, HttpStatus.UNAUTHORIZED, "FAIL", "first");
        login("admin", HttpStatus.OK, "SUCCESS_GRACE_PERIOD", "grace");
        bridgeLink.expect(requestTo(API + "/users/1/password"))
                .andExpect(method(HttpMethod.PUT)).andExpect(header(HttpHeaders.COOKIE, "JSESSIONID=grace"))
                .andExpect(content().string(PASSWORD))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));
        login(PASSWORD, HttpStatus.OK, "SUCCESS", "new");
        deploySteps("new", "STARTED");

        assertThat(client(PASSWORD).deploy(CHANNEL)).isEqualTo("STARTED");
        bridgeLink.verify();
    }

    @Test
    void aPasswordThatBreaksBridgeLinksPolicyIsReportedWithItsRules() {
        String weak = "choose-a-strong-password"; // the placeholder in .env.example
        login(weak, HttpStatus.UNAUTHORIZED, "FAIL", "first");
        login("admin", HttpStatus.OK, "SUCCESS_GRACE_PERIOD", "grace");
        bridgeLink.expect(requestTo(API + "/users/1/password"))
                .andExpect(method(HttpMethod.PUT))
                .andRespond(withSuccess("<list><string>Password must contain 1 uppercase letter(s)</string>"
                        + "<string>Password must contain 1 special character(s)</string></list>", MediaType.APPLICATION_XML));

        assertThatThrownBy(() -> client(weak).deploy(CHANNEL))
                .isInstanceOf(BridgeLinkException.class)
                .hasMessageContaining("rejected BRIDGELINK_PASSWORD as its new password: Password must contain 1 "
                        + "uppercase letter(s); Password must contain 1 special character(s).")
                .hasMessageNotContaining(weak);
        bridgeLink.verify();
    }

    @Test
    void wrongPasswordIsReportedWithAHintButNotPrinted() {
        login(PASSWORD, HttpStatus.UNAUTHORIZED, "FAIL", "first");
        login("admin", HttpStatus.UNAUTHORIZED, "FAIL", "second");

        assertThatThrownBy(() -> client(PASSWORD).deploy(CHANNEL))
                .isInstanceOf(BridgeLinkException.class)
                .hasMessageContaining("Wrong BRIDGELINK_USERNAME or BRIDGELINK_PASSWORD?")
                .hasMessageNotContaining(PASSWORD);
    }

    @Test
    void aChannelThatDoesNotStartIsAnError() {
        login(PASSWORD, HttpStatus.OK, "SUCCESS", "abc");
        deploySteps("abc", "STOPPED");

        assertThatThrownBy(() -> client(PASSWORD).deploy(CHANNEL))
                .isInstanceOf(BridgeLinkException.class)
                .hasMessageContaining("state is STOPPED, not STARTED");
    }

    @Test
    void withoutAPasswordNothingIsSent() {
        assertThatThrownBy(() -> client("").deploy(CHANNEL))
                .isInstanceOf(BridgeLinkException.class)
                .hasMessageContaining("BRIDGELINK_PASSWORD is not set");
        bridgeLink.verify(); // no request expected, none made
    }

    @Test
    void thePasswordIsNeverInTheSettingsText() {
        assertThat(new BridgeLinkProperties("https://bridgelink:8443", "admin", PASSWORD, true).toString())
                .doesNotContain(PASSWORD).contains("***");
    }
}
