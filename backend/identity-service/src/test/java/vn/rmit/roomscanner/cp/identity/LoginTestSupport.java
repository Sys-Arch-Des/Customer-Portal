package vn.rmit.roomscanner.cp.identity;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.BeforeEach;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.utility.DockerImageName;

import com.jayway.jsonpath.JsonPath;

import vn.rmit.roomscanner.cp.identity.mail.ActivationMailer;
import vn.rmit.roomscanner.cp.identity.repository.LoginRepository;

abstract class LoginTestSupport extends IdentityTestDatabases {
    static final String PASSWORD = "Passw0rd!";
    static final String WRONG = "Wrong-Passw0rd";
    static final String CLOUDINARY_CLOUD = "demo-cloud";
    static final String CLOUDINARY_SECRET = "test-secret";

    static final GenericContainer<?> ROUTING_REDIS = redis();
    static final GenericContainer<?> REVOCATION_REDIS = redis();

    static {
        Startables.deepStart(ROUTING_REDIS, REVOCATION_REDIS).join();
    }

    @DynamicPropertySource
    static void redisInstances(DynamicPropertyRegistry registry) {
        registry.add("ROUTING_REDIS_HOST", ROUTING_REDIS::getHost);
        registry.add("ROUTING_REDIS_PORT", () -> ROUTING_REDIS.getMappedPort(6379));
        registry.add("REVOCATION_REDIS_HOST", REVOCATION_REDIS::getHost);
        registry.add("REVOCATION_REDIS_PORT", () -> REVOCATION_REDIS.getMappedPort(6379));
        registry.add("REVOCATION_REDIS_PORT", () -> REVOCATION_REDIS.getMappedPort(6379));
        registry.add("cp.identity.cloudinary.url",
                () -> "cloudinary://test-key:" + CLOUDINARY_SECRET + "@" + CLOUDINARY_CLOUD);

    }

    @Autowired
    protected MockMvc mvc;

    @MockitoBean
    protected ActivationMailer mailer;

    @MockitoSpyBean
    protected LoginRepository logins;

    @BeforeEach
    void mailerAcceptsEveryEmail() {
        when(mailer.sendActivation(anyString(), anyString(), any())).thenReturn(true);
    }

    record Account(String email, String phone) {
    }

    //Registered but not activated
    protected Account registered(String country) throws Exception {
        String email = "login_" + UUID.randomUUID().toString().substring(0, 8) + "@example.com";
        String phone = ("TH".equals(country) ? "+668" : "+849")
                + ThreadLocalRandom.current().nextInt(10_000_000, 99_999_999);
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON).content("""
                {"email": "%s", "phone": "%s", "countryOfResidence": "%s", "birthday": "2000-06-15",
                 "password": "%s", "passportNumber": null}
                """.formatted(email, phone, country, PASSWORD)))
                .andExpect(status().isCreated());
        return new Account(email, phone);
    }

    protected Account activated(String country) throws Exception {
        Account account = registered(country);
        ArgumentCaptor<String> link = ArgumentCaptor.forClass(String.class);
        verify(mailer).sendActivation(eq(account.email()), link.capture(), any());
        String token = link.getValue().substring(link.getValue().indexOf("token=") + "token=".length());
        mvc.perform(post("/api/v1/auth/activate").contentType(MediaType.APPLICATION_JSON)
                .content("{\"activationToken\": \"" + token + "\"}"))
                .andExpect(status().isOk());
        return account;
    }

    protected ResultActions login(String identifier, String password) throws Exception {
        return mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"identifier\": \"%s\", \"password\": \"%s\"}".formatted(identifier, password)));
    }

    protected ResultActions refresh(String refreshToken) throws Exception {
        return mvc.perform(post("/api/v1/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\": \"" + refreshToken + "\"}"));
    }

    protected ResultActions logout(String refreshToken, String accessToken) throws Exception {
        MockHttpServletRequestBuilder request = post("/api/v1/auth/logout").contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\": \"" + refreshToken + "\"}");
        return mvc.perform(withBearer(request, accessToken));
    }

    protected ResultActions me(String accessToken) throws Exception {
        return mvc.perform(withBearer(get("/api/v1/customers/me"), accessToken));
    }

    protected static String field(MvcResult result, String path) throws Exception {
        return JsonPath.read(result.getResponse().getContentAsString(), path);
    }

    private static MockHttpServletRequestBuilder withBearer(MockHttpServletRequestBuilder request, String token) {
        return token == null ? request : request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
    }

    private static GenericContainer<?> redis() {
        return new GenericContainer<>(DockerImageName.parse("redis:7-alpine")).withExposedPorts(6379);
    }
}