package pl.piomin.services.gateway;

import java.time.Duration;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.cloud.gateway.config.HttpClientProperties;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.testcontainers.consul.ConsulContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Routing rules of the gateway, with a real Consul in which no business service is registered:
 * a matching route reaches the load balancer (503: no instance), the others are answered by the
 * gateway itself. End-to-end routing to the real services is tested on the running stack.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.security.admin.username=admin", "app.security.admin.password=admin-secret"})
@Testcontainers
public class GatewayControllerTest {

    @Container
    static ConsulContainer consulContainer = new ConsulContainer("consul:1.15")
            .withConsulCommand("kv put config/gateway-service test=abc");

    @BeforeAll
    static void init() {
        System.setProperty("spring.cloud.consul.port", consulContainer.getFirstMappedPort().toString());
        System.setProperty("spring.config.import", "optional:consul:localhost:" + consulContainer.getFirstMappedPort());
    }

    @LocalServerPort
    int port;

    @Autowired
    HttpClientProperties httpClientProperties;

    WebTestClient client;

    @BeforeEach
    void setUp() {
        // Routing is tested as an authenticated API client (HTTP Basic); see GatewaySecurityTest.
        client = WebTestClient.bindToServer().baseUrl("http://localhost:" + port)
                .defaultHeaders(headers -> headers.setBasicAuth("admin", "admin-secret"))
                .responseTimeout(Duration.ofSeconds(30)).build();
    }

    @Test
    void ownHealthEndpointAnswersWithoutLogin() {
        WebTestClient.bindToServer().baseUrl("http://localhost:" + port).build()
                .get().uri("/actuator/health").exchange().expectStatus().isOk();
    }

    @Test
    void unknownPathGives404() {
        client.get().uri("/unknown/1").exchange().expectStatus().isNotFound();
    }

    @Test
    void servicesPrometheusEndpointsAreNotExposed() {
        for (String service : new String[]{"account", "customer", "order", "product"}) {
            client.get().uri("/" + service + "/actuator/prometheus").exchange().expectStatus().isNotFound();
        }
    }

    @Test
    void serviceRouteWithoutRegisteredInstanceGives503() {
        client.get().uri("/product/1").exchange().expectStatus().isEqualTo(503);
        client.post().uri("/order/").bodyValue("{}").exchange().expectStatus().isEqualTo(503);
    }

    @Test
    void backendTimeoutsAreConfigured() {
        assertEquals(5000, httpClientProperties.getConnectTimeout());
        assertEquals(Duration.ofSeconds(30), httpClientProperties.getResponseTimeout());
    }

}
