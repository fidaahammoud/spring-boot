package pl.piomin.services.customer;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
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
import pl.piomin.services.customer.model.Customer;
import pl.piomin.services.customer.model.CustomerType;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import feign.FeignException;
import feign.Request;
import feign.RetryableException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import pl.piomin.services.customer.client.AccountClient;
import pl.piomin.services.customer.model.Account;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@AutoConfigureRestTestClient
public class CustomerControllerTests {

    @Autowired
    RestTestClient restClient;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    CircuitBreakerRegistry breakers;

    @MockitoBean
    AccountClient accountClient;

    @Container
    static ConsulContainer consulContainer = new ConsulContainer("consul:1.15")
            .withConsulCommand("kv put config/customer-service test=abc");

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
    void findAll() {
        List<Long> ids = List.of(1L, 2L, 3L);
        restClient.post().uri("/ids").body(ids)
                .exchange()
                .expectStatus().isOk()
                .expectBody(Customer[].class)
                .value(customers -> assertEquals(3, customers.length));
    }

    @Test
    void findById() {
        restClient.get().uri("/{id}", 1L)
                .exchange()
                .expectStatus().isOk()
                .expectBody(Customer.class)
                .value(Assertions::assertNotNull)
                .value(customer -> assertNotNull(customer.getId()));
    }

    @Test
    void add() {
        Customer c = new Customer("John Scott", CustomerType.NEW);
        restClient.post().uri("/").body(c)
                .exchange()
                .expectStatus().isOk()
                .expectBody(Customer.class)
                .value(Assertions::assertNotNull)
                .value(customer -> assertNotNull(customer.getId()));
    }

@Test
    void findByIdWithAccounts() {
        when(accountClient.findByCustomer(1L)).thenReturn(List.of(new Account(1L, "1234567890", 50000)));
        restClient.get().uri("/withAccounts/{id}", 1L).exchange()
                .expectStatus().isOk()
                .expectBody(Customer.class)
                .value(customer -> assertEquals(1L, customer.getId()))
                .value(customer -> assertEquals(1, customer.getAccounts().size()))
                .value(customer -> assertEquals(50000, customer.getAccounts().getFirst().getBalance()));
    }

    @Test
    void unknownCustomerGives404WithoutCallingAccountService() {
        restClient.get().uri("/{id}", 999999).exchange()
                .expectStatus().isNotFound()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.detail").isEqualTo("Customer 999999 not found");
        restClient.get().uri("/withAccounts/{id}", 999999).exchange().expectStatus().isNotFound();
        restClient.delete().uri("/{id}", 999999).exchange().expectStatus().isNotFound();
        Customer ghost = new Customer("Ghost", CustomerType.NEW);
        ghost.setId(999999L);
        restClient.put().uri("/").body(ghost).exchange().expectStatus().isNotFound();
        verify(accountClient, never()).findByCustomer(999999L);
    }

    /** The tests share one application context: each starts with a closed circuit (docs/resilience.md). */
    @BeforeEach
    void closedCircuits() {
        breakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
    }

    private static RetryableException connectionRefused() {
        return new RetryableException(-1, "Connection refused",
                Request.HttpMethod.GET, new java.net.ConnectException("Connection refused"), (Long) null,
                Request.create(Request.HttpMethod.GET, "/customer/2", Map.of(), null, StandardCharsets.UTF_8, null));
    }

    @Test
    void accountServiceFailureGives503InsteadOfAnEmptyAccountList() {
        when(accountClient.findByCustomer(2L)).thenThrow(connectionRefused());
        restClient.get().uri("/withAccounts/{id}", 2L).exchange()
                .expectStatus().isEqualTo(503)
                .expectBody().jsonPath("$.detail").isEqualTo("account-service is unavailable");
        verify(accountClient, times(3)).findByCustomer(2L);   // connection refused: 1 call + 2 retries
    }

    @Test
    void openCircuitFailsFastWithRetryAfterWithoutCallingAccountService() {
        when(accountClient.findByCustomer(2L)).thenThrow(connectionRefused());
        restClient.get().uri("/withAccounts/{id}", 2L).exchange().expectStatus().isEqualTo(503);   // 3 failed calls
        restClient.get().uri("/withAccounts/{id}", 2L).exchange().expectStatus().isEqualTo(503);   // 5th failure: OPEN
        assertEquals(CircuitBreaker.State.OPEN, breakers.circuitBreaker("account-service").getState());

        clearInvocations(accountClient);
        restClient.get().uri("/withAccounts/{id}", 2L).exchange()
                .expectStatus().isEqualTo(503)
                .expectHeader().valueEquals("Retry-After", "10")
                .expectBody().jsonPath("$.detail").value(String.class, d -> Assertions.assertTrue(
                        d.startsWith("account-service is temporarily unavailable (circuit breaker open"), d));
        verify(accountClient, never()).findByCustomer(2L);
    }

    @Test
    void httpErrorOfAccountServiceIsNotRetried() {
        FeignException badRequest = FeignException.errorStatus("findByCustomer", feign.Response.builder().status(400)
                .request(Request.create(Request.HttpMethod.GET, "/customer/2", Map.of(), null, StandardCharsets.UTF_8, null))
                .headers(Map.of()).build());
        when(accountClient.findByCustomer(2L)).thenThrow(badRequest);
        restClient.get().uri("/withAccounts/{id}", 2L).exchange().expectStatus().isEqualTo(503);
        verify(accountClient, times(1)).findByCustomer(2L);
        assertEquals(0, breakers.circuitBreaker("account-service").getMetrics().getNumberOfFailedCalls(), "4xx: not a failure");
    }

    @Test
    void customerWithAccountsCannotBeDeleted() {
        Customer c = restClient.post().uri("/").body(new Customer("Owner", CustomerType.REGULAR)).exchange()
                .expectStatus().isOk().returnResult(Customer.class).getResponseBody();
        when(accountClient.findByCustomer(c.getId())).thenReturn(List.of(new Account(5L, "X", 0)));
        restClient.delete().uri("/{id}", c.getId()).exchange().expectStatus().isEqualTo(409);
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM customer WHERE id = ?", Integer.class, c.getId()));

        when(accountClient.findByCustomer(c.getId())).thenReturn(List.of());
        restClient.delete().uri("/{id}", c.getId()).exchange().expectStatus().isOk();
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM customer WHERE id = ?", Integer.class, c.getId()));
    }

    @Test
    void updatePersists() {
        Customer c = restClient.post().uri("/").body(new Customer("Before", CustomerType.NEW)).exchange()
                .returnResult(Customer.class).getResponseBody();
        c.setName("After");
        c.setType(CustomerType.VIP);
        restClient.put().uri("/").body(c).exchange().expectStatus().isOk();
        assertEquals(Map.of("name", "After", "type", "VIP"),
                jdbc.queryForMap("SELECT name, type FROM customer WHERE id = ?", c.getId()));
    }

    @Test
    void invalidCustomersAreRejectedWith400() {
        restClient.post().uri("/").contentType(MediaType.APPLICATION_JSON).body("{\"name\":\"\"}")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.errors.name").exists()
                .jsonPath("$.errors.type").exists();
        restClient.post().uri("/").contentType(MediaType.APPLICATION_JSON).body("{\"name\":\"A\",\"type\":\"GOLD\"}")
                .exchange().expectStatus().isBadRequest();
        restClient.put().uri("/").body(new Customer("NoId", CustomerType.NEW)).exchange().expectStatus().isBadRequest();
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("INSERT INTO customer (name, type) VALUES (NULL, 'NEW')"));
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("INSERT INTO customer (name, type) VALUES ('A', NULL)"));
    }

    @Test
    void listsAllCustomersSortedById() {
        restClient.get().uri("/").exchange()
                .expectStatus().isOk()
                .expectBody(Customer[].class)
                .value(customers -> {
                    assertEquals(jdbc.queryForObject("SELECT count(*) FROM customer", Integer.class), customers.length);
                    assertEquals(1L, customers[0].getId());
                    assertEquals("John Scott", customers[0].getName());
                });
    }
}
