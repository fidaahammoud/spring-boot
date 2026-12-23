package pl.piomin.services.gateway;

import java.time.Duration;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.reactive.function.BodyInserters;
import org.testcontainers.consul.ConsulContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Login, sessions, CSRF, roles and lockout of the gateway (SecurityConfig). No business service is
 * registered in Consul, so an AUTHORIZED request to a service route ends in 503 (no instance):
 * 401/403 prove the request was stopped by security, 503 that it was let through.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.security.admin.username=admin", "app.security.admin.password=admin-secret",
        "app.security.viewer.username=viewer", "app.security.viewer.password=viewer-secret",
        "app.security.max-failed-attempts=3", "app.security.lock-duration=2s"})
@Testcontainers
class GatewaySecurityTest {

    @Container
    static ConsulContainer consulContainer = new ConsulContainer("consul:1.15");

    @BeforeAll
    static void init() {
        System.setProperty("spring.cloud.consul.port", consulContainer.getFirstMappedPort().toString());
        System.setProperty("spring.config.import", "optional:consul:localhost:" + consulContainer.getFirstMappedPort());
    }

    @LocalServerPort
    int port;

    WebTestClient client;

    @BeforeEach
    void setUp() {
        client = WebTestClient.bindToServer().baseUrl("http://localhost:" + port)
                .responseTimeout(Duration.ofSeconds(30)).build();
    }

    /** A browser session: cookies kept between requests, like the web console. */
    final class Browser {
        String session;
        String xsrf;

        void remember(EntityExchangeResult<?> result) {
            ResponseCookie s = result.getResponseCookies().getFirst("SESSION");
            if (s != null) session = s.getValue().isEmpty() ? null : s.getValue();
            ResponseCookie x = result.getResponseCookies().getFirst("XSRF-TOKEN");
            if (x != null) xsrf = x.getValue().isEmpty() ? null : x.getValue();
        }

        WebTestClient.RequestHeadersSpec<?> with(WebTestClient.RequestHeadersSpec<?> spec, boolean csrf) {
            spec.cookies(c -> {
                if (session != null) c.add("SESSION", session);
                if (xsrf != null) c.add("XSRF-TOKEN", xsrf);
            });
            if (csrf && xsrf != null) spec.header("X-XSRF-TOKEN", xsrf);
            return spec;
        }

        EntityExchangeResult<byte[]> get(String uri) {
            EntityExchangeResult<byte[]> r = with(client.get().uri(uri), false).exchange().expectBody().returnResult();
            remember(r);
            return r;
        }

        EntityExchangeResult<byte[]> post(String uri, boolean csrf) {
            EntityExchangeResult<byte[]> r = with(client.post().uri(uri).contentType(MediaType.APPLICATION_JSON)
                    .bodyValue("{}"), csrf).exchange().expectBody().returnResult();
            remember(r);
            return r;
        }

        EntityExchangeResult<byte[]> login(String username, String password, boolean csrf) {
            var spec = client.post().uri("/auth/login").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(BodyInserters.fromFormData("username", username).with("password", password));
            EntityExchangeResult<byte[]> r = with(spec, csrf).exchange().expectBody().returnResult();
            remember(r);
            return r;
        }
    }

    private static String body(EntityExchangeResult<byte[]> result) {
        return result.getResponseBody() == null ? "" : new String(result.getResponseBody());
    }

    @Test
    void apiNeedsAuthenticationAndAnswersAProblemWithoutBasicChallenge() {
        client.get().uri("/product/1").exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectHeader().doesNotExist(HttpHeaders.WWW_AUTHENTICATE)
                .expectBody().jsonPath("$.status").isEqualTo(401);
        // A write without session and without CSRF token is stopped by the CSRF check first.
        client.post().uri("/order/").bodyValue("{}").exchange().expectStatus().isForbidden();
        client.get().uri("/auth/me").exchange().expectStatus().isUnauthorized();
        client.get().uri("/actuator/health").exchange().expectStatus().isOk();
    }

    @Test
    void basicAuthForApiClients() {
        client.get().uri("/product/1").headers(h -> h.setBasicAuth("admin", "wrong")).exchange()
                .expectStatus().isUnauthorized();
        // No CSRF token needed with Basic; 503 = authorized and routed (no instance registered).
        client.post().uri("/order/").headers(h -> h.setBasicAuth("admin", "admin-secret")).bodyValue("{}").exchange()
                .expectStatus().isEqualTo(503);
        client.get().uri("/auth/me").headers(h -> h.setBasicAuth("admin", "admin-secret")).exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.username").isEqualTo("admin").jsonPath("$.roles[0]").isEqualTo("ADMIN");
        // Stateless: no session cookie for API clients.
        EntityExchangeResult<byte[]> r = client.get().uri("/auth/me").headers(h -> h.setBasicAuth("admin", "admin-secret"))
                .exchange().expectBody().returnResult();
        assertNull(r.getResponseCookies().getFirst("SESSION"));
    }

    @Test
    void viewerCanReadButNotWrite() {
        client.get().uri("/product/1").headers(h -> h.setBasicAuth("viewer", "viewer-secret")).exchange()
                .expectStatus().isEqualTo(503);
        client.put().uri("/order/1").headers(h -> h.setBasicAuth("viewer", "viewer-secret")).exchange()
                .expectStatus().isForbidden()
                .expectBody().jsonPath("$.detail").value(d -> assertTrue(d.toString().contains("read-only")));
    }

    @Test
    void browserSessionLoginCsrfAndLogout() {
        Browser browser = new Browser();
        // 1. First call: 401, but the XSRF-TOKEN cookie is issued (readable by the app, not HttpOnly).
        EntityExchangeResult<byte[]> first = browser.get("/auth/me");
        assertEquals(401, first.getStatus().value());
        assertNotNull(browser.xsrf);
        assertTrue(!first.getResponseCookies().getFirst("XSRF-TOKEN").isHttpOnly());
        assertEquals("Strict", first.getResponseCookies().getFirst("XSRF-TOKEN").getSameSite());

        // 2. Login without the CSRF header is refused.
        assertEquals(403, browser.login("admin", "admin-secret", false).getStatus().value());
        // 3. Wrong password: 401 problem.
        EntityExchangeResult<byte[]> wrong = browser.login("admin", "nope", true);
        assertEquals(401, wrong.getStatus().value());
        assertTrue(body(wrong).contains("Invalid username or password"));

        // 4. Login: 200 + user JSON + HttpOnly SameSite=Strict session cookie.
        String before = browser.session;
        EntityExchangeResult<byte[]> ok = browser.login("admin", "admin-secret", true);
        assertEquals(200, ok.getStatus().value());
        assertTrue(body(ok).contains("\"username\":\"admin\""));
        ResponseCookie sessionCookie = ok.getResponseCookies().getFirst("SESSION");
        assertNotNull(sessionCookie);
        assertTrue(sessionCookie.isHttpOnly());
        assertEquals("Strict", sessionCookie.getSameSite());
        assertNotEquals(before, browser.session);

        // 5. The session authenticates; writes still need the CSRF header.
        assertEquals(200, browser.get("/auth/me").getStatus().value());
        assertEquals(403, browser.post("/order/", false).getStatus().value());
        assertEquals(503, browser.post("/order/", true).getStatus().value());

        // 6. Logout ends the session.
        assertEquals(204, browser.post("/auth/logout", true).getStatus().value());
        String oldSession = browser.session;
        browser.session = oldSession; // replaying the old cookie must not work
        assertEquals(401, browser.get("/auth/me").getStatus().value());
    }

    @Test
    void repeatedFailuresLockTheUsernameForAWhile() throws InterruptedException {
        for (int i = 0; i < 3; i++)
            client.get().uri("/auth/me").headers(h -> h.setBasicAuth("viewer", "bad")).exchange()
                    .expectStatus().isUnauthorized();
        // Locked: even the right password is refused.
        client.get().uri("/auth/me").headers(h -> h.setBasicAuth("viewer", "viewer-secret")).exchange()
                .expectStatus().isUnauthorized();
        Browser browser = new Browser();
        browser.get("/auth/me");
        EntityExchangeResult<byte[]> locked = browser.login("viewer", "viewer-secret", true);
        assertEquals(401, locked.getStatus().value());
        assertTrue(body(locked).contains("Too many failed logins"));
        Thread.sleep(2100);
        client.get().uri("/auth/me").headers(h -> h.setBasicAuth("viewer", "viewer-secret")).exchange()
                .expectStatus().isOk();
    }
}
