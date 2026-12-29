package pl.piomin.services;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.client.RestTestClient;

/** With the local profile the H2 console opens without a token, while the API stays protected. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
@ActiveProfiles("local")
class H2ConsoleTest {

    @Autowired
    private RestTestClient client;

    @Test
    void opensConsoleWithoutToken() {
        client.get().uri("/h2-console/login.jsp").exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Frame-Options", "SAMEORIGIN");
    }

    @Test
    void keepsApiProtected() {
        client.get().uri("/api/v1/persons").exchange().expectStatus().isUnauthorized();
    }
}
