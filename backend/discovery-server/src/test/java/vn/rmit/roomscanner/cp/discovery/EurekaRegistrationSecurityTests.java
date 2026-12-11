package vn.rmit.roomscanner.cp.discovery;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

/** BE-U06 (M2-05): only clients holding the Eureka credentials can register or read the registry. */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.security.user.name=eureka", "spring.security.user.password=test-secret"})
class EurekaRegistrationSecurityTests {

    private static final String APP = "CP-SMOKE-SERVICE";

    @Autowired
    private TestRestTemplate rest;

    @Test
    void unregisteredClientCannotRegister() {
        ResponseEntity<String> response = register(rest, "CP-ANONYMOUS-SERVICE");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(rest.withBasicAuth("eureka", "test-secret")
                .getForEntity("/eureka/apps/CP-ANONYMOUS-SERVICE", String.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void clientWithWrongPasswordCannotRegister() {
        ResponseEntity<String> response = register(rest.withBasicAuth("eureka", "wrong-password"), "CP-WRONG-PASSWORD");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(rest.withBasicAuth("eureka", "test-secret")
                .getForEntity("/eureka/apps/CP-WRONG-PASSWORD", String.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void anonymousClientCannotReadTheRegistry() {
        assertThat(rest.getForEntity("/eureka/apps", String.class).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void clientWithCredentialsRegistersAndIsListed() {
        TestRestTemplate authorised = rest.withBasicAuth("eureka", "test-secret");

        assertThat(register(authorised, APP).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        ResponseEntity<String> listed = authorised.getForEntity("/eureka/apps/" + APP, String.class);
        assertThat(listed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(listed.getBody()).contains("cp-smoke-1");
    }

    @Test
    void healthIsPublicForContainerHealthChecks() {
        assertThat(rest.getForEntity("/actuator/health", String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    private static ResponseEntity<String> register(TestRestTemplate client, String app) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        String instance = """
                {"instance": {
                  "instanceId": "cp-smoke-1",
                  "hostName": "localhost",
                  "app": "%s",
                  "ipAddr": "127.0.0.1",
                  "status": "UP",
                  "port": {"$": 8001, "@enabled": "true"},
                  "dataCenterInfo": {
                    "@class": "com.netflix.appinfo.InstanceInfo$DefaultDataCenterInfo",
                    "name": "MyOwn"
                  }
                }}
                """.formatted(app);
        return client.exchange("/eureka/apps/" + app, HttpMethod.POST, new HttpEntity<>(instance, headers), String.class);
    }
}
