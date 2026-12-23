package pl.piomin.services.product;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.testcontainers.consul.ConsulContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import pl.piomin.services.product.model.Product;

import java.util.List;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@AutoConfigureRestTestClient
public class ProductControllerTests {

    @Autowired
    RestTestClient restClient;

    @Autowired
    JdbcTemplate jdbc;

    @Container
    static ConsulContainer consulContainer = new ConsulContainer("consul:1.15")
            .withConsulCommand("kv put config/product-service test=abc");

    // Throwaway PostgreSQL (same version as in docker-compose.yml); @ServiceConnection
    // points spring.datasource.* at it, and Flyway creates the schema and demo data.
    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:18.7-alpine");

    @BeforeAll
    static void init() {
        System.setProperty("spring.cloud.consul.port", consulContainer.getFirstMappedPort().toString());
        System.setProperty("spring.config.import", "optional:consul:localhost:" + consulContainer.getFirstMappedPort());
    }

    @Test
    void findDemoProducts() {
        restClient.post().uri("/ids").body(List.of(1L, 2L, 3L))
                .exchange()
                .expectStatus().isOk()
                .expectBody(Product[].class)
                .value(products -> assertEquals(3, products.length));
    }

    @Test
    void createReadUpdateDelete() {
        Product created = restClient.post().uri("/").body(new Product("CrudTest", 999))
                .exchange()
                .expectStatus().isOk()
                .returnResult(Product.class)
                .getResponseBody();
        assertNotNull(created);
        assertNotNull(created.getId());

        created.setPrice(1999);
        restClient.put().uri("/").body(created)
                .exchange()
                .expectStatus().isOk();

        restClient.get().uri("/{id}", created.getId())
                .exchange()
                .expectStatus().isOk()
                .expectBody(Product.class)
                .value(p -> assertEquals(1999, p.getPrice()));

        restClient.delete().uri("/{id}", created.getId())
                .exchange()
                .expectStatus().isOk();

        // an unknown (here: deleted) id is a 404 problem (before: 200 with an empty body)
        restClient.get().uri("/{id}", created.getId())
                .exchange()
                .expectStatus().isNotFound()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.detail").isEqualTo("Product " + created.getId() + " not found");
        restClient.delete().uri("/{id}", created.getId()).exchange().expectStatus().isNotFound();
        restClient.put().uri("/").body(created).exchange().expectStatus().isNotFound();
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM product WHERE id = ?", Integer.class, created.getId()));
    }

    @Test
    void unknownIdsAreAbsentFromBulkLookup() {
        restClient.post().uri("/ids").body(List.of(1L, 999999L))
                .exchange()
                .expectStatus().isOk()
                .expectBody(Product[].class)
                .value(products -> assertEquals(1, products.length));
        restClient.post().uri("/ids").contentType(MediaType.APPLICATION_JSON).body("[1,null]")
                .exchange().expectStatus().isBadRequest();
    }

    @Test
    void invalidProductsAreRejectedWith400() {
        restClient.post().uri("/").contentType(MediaType.APPLICATION_JSON).body("{\"name\":\"\",\"price\":-5}")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.errors.name").exists()
                .jsonPath("$.errors.price").exists();
        restClient.put().uri("/").body(new Product("NoId", 10)).exchange().expectStatus().isBadRequest();
        restClient.get().uri("/abc").exchange().expectStatus().isBadRequest();
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("INSERT INTO product (name, price) VALUES ('Bad', -1)"));
    }

    @Test
    void listsAllProductsSortedById() {
        restClient.get().uri("/").exchange()
                .expectStatus().isOk()
                .expectBody(Product[].class)
                .value(products -> {
                    assertEquals(jdbc.queryForObject("SELECT count(*) FROM product", Integer.class), products.length);
                    assertEquals(1L, products[0].getId());
                });
    }
}
