package pl.piomin.services;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient;
import pl.piomin.services.config.FailedAuthLimiter;
import pl.piomin.services.person.PersonRepository;

/** Signs real JWTs with a throwaway key, so signature, issuer, audience and expiry checks all run. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
class PersonApiTest {

    private static final String ISSUER = "http://localhost:8081/realms/persons";
    private static final String URL = "/api/v1/persons";
    private static final KeyPair KEYS = generateKeys();

    @Autowired
    private RestTestClient client;

    @Autowired
    private PersonRepository repository;

    @Autowired
    private FailedAuthLimiter limiter;

    /** Stands in for Keycloak's JWK Set endpoint, the same wiring Docker Compose uses. */
    @DynamicPropertySource
    static void jwkSet(DynamicPropertyRegistry registry) throws IOException {
        byte[] jwks = new JWKSet(new RSAKey.Builder((RSAPublicKey) KEYS.getPublic()).build())
                .toString().getBytes(StandardCharsets.UTF_8);
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/certs", exchange -> {
            exchange.sendResponseHeaders(200, jwks.length);
            try (var out = exchange.getResponseBody()) {
                out.write(jwks);
            }
        });
        server.start();
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri",
                () -> "http://localhost:" + server.getAddress().getPort() + "/certs");
    }

    @BeforeEach
    void clean() {
        repository.deleteAll();
        limiter.reset();
    }

    @Test
    void createsReadsUpdatesAndDeletes() {
        long id = create("jane@example.com");

        send(HttpMethod.GET, URL + "/" + id, readToken(), null).expectStatus().isOk()
                .expectBody().jsonPath("$.email").isEqualTo("jane@example.com");
        send(HttpMethod.GET, URL, readToken(), null).expectStatus().isOk()
                .expectBody().jsonPath("$.page.totalElements").isEqualTo(1);
        send(HttpMethod.PUT, URL + "/" + id, writeToken(), update("Janet", 0)).expectStatus().isOk()
                .expectBody().jsonPath("$.firstName").isEqualTo("Janet").jsonPath("$.version").isEqualTo(1);
        send(HttpMethod.DELETE, URL + "/" + id, writeToken(), null).expectStatus().isNoContent();
        send(HttpMethod.GET, URL + "/" + id, readToken(), null).expectStatus().isNotFound();
    }

    @Test
    void rejectsInvalidInput() {
        send(HttpMethod.POST, URL, writeToken(), Map.of("firstName", "", "email", "nope"))
                .expectStatus().isBadRequest().expectBody().jsonPath("$.errors").isNotEmpty();
        send(HttpMethod.GET, URL + "?sort=unknown", readToken(), null).expectStatus().isBadRequest();
    }

    @Test
    void rejectsDuplicateEmailAndStaleVersion() {
        long id = create("jane@example.com");

        send(HttpMethod.POST, URL, writeToken(), person("jane@example.com")).expectStatus().isEqualTo(409);
        send(HttpMethod.PUT, URL + "/" + id, writeToken(), update("Janet", 7)).expectStatus().isEqualTo(409);
    }

    @Test
    void treatsEmailAsCaseInsensitive() {
        create("jane@example.com");

        send(HttpMethod.POST, URL, writeToken(), person("JANE@EXAMPLE.COM")).expectStatus().isEqualTo(409);
    }

    @Test
    void returnsNotFoundForUnknownPerson() {
        send(HttpMethod.PUT, URL + "/999", writeToken(), update("Janet", 0)).expectStatus().isNotFound();
        send(HttpMethod.DELETE, URL + "/999", writeToken(), null).expectStatus().isNotFound();
    }

    @Test
    void rejectsMissingOrInvalidToken() {
        Instant later = Instant.now().plusSeconds(300);
        for (String token : new String[] {
                null,
                "garbage",
                token(ISSUER, "persons-api", Instant.now().minusSeconds(600), "persons.read"),
                token("http://evil.example.com", "persons-api", later, "persons.read"),
                token(ISSUER, "other-api", later, "persons.read")}) {
            send(HttpMethod.GET, URL, token, null).expectStatus().isUnauthorized()
                    .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON);
        }
    }

    @Test
    void rejectsMissingScope() {
        send(HttpMethod.POST, URL, readToken(), person("jane@example.com")).expectStatus().isForbidden();
        send(HttpMethod.GET, URL, token("other"), null).expectStatus().isForbidden();
    }

    @Test
    void blocksClientAfterTenFailedAttempts() {
        for (int i = 0; i < 10; i++) {
            send(HttpMethod.GET, URL, "garbage", null).expectStatus().isUnauthorized();
        }

        send(HttpMethod.GET, URL, readToken(), null).expectStatus().isEqualTo(429)
                .expectHeader().valueEquals(HttpHeaders.RETRY_AFTER, "60");
    }

    @Test
    void exposesOnlyHealthWithoutToken() {
        send(HttpMethod.GET, "/actuator/health/readiness", null, null).expectStatus().isOk();
        send(HttpMethod.GET, "/actuator/info", null, null).expectStatus().isUnauthorized();
        // The H2 console exists only with the local profile
        send(HttpMethod.GET, "/h2-console/", null, null).expectStatus().isUnauthorized();
    }

    private long create(String email) {
        Map<?, ?> body = send(HttpMethod.POST, URL, writeToken(), person(email))
                .expectStatus().isCreated()
                .expectHeader().exists(HttpHeaders.LOCATION)
                .expectBody(Map.class).returnResult().getResponseBody();
        return ((Number) body.get("id")).longValue();
    }

    private RestTestClient.ResponseSpec send(HttpMethod method, String url, String token, Object body) {
        var request = client.method(method).uri(url);
        if (token != null) {
            request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        return body == null ? request.exchange() : request.body(body).exchange();
    }

    private static Map<String, Object> person(String email) {
        return Map.of("firstName", "Jane", "lastName", "Doe", "email", email, "dateOfBirth", "1990-04-12");
    }

    private static Map<String, Object> update(String firstName, int version) {
        return Map.of("firstName", firstName, "lastName", "Doe", "email", "jane@example.com", "version", version);
    }

    private static String readToken() {
        return token("persons.read");
    }

    private static String writeToken() {
        return token("persons.read persons.write");
    }

    private static String token(String scope) {
        return token(ISSUER, "persons-api", Instant.now().plusSeconds(300), scope);
    }

    private static String token(String issuer, String audience, Instant expiresAt, String scope) {
        RSAKey key = new RSAKey.Builder((RSAPublicKey) KEYS.getPublic())
                .privateKey((RSAPrivateKey) KEYS.getPrivate())
                .build();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(issuer)
                .audience(List.of(audience))
                .issuedAt(expiresAt.minusSeconds(600))
                .expiresAt(expiresAt)
                .claim("scope", scope)
                .build();
        return new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(key)))
                .encode(JwtEncoderParameters.from(claims))
                .getTokenValue();
    }

    private static KeyPair generateKeys() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
