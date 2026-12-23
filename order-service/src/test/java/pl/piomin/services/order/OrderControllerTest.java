package pl.piomin.services.order;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.testcontainers.consul.ConsulContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import pl.piomin.services.order.client.AccountClient;
import pl.piomin.services.order.client.CustomerClient;
import pl.piomin.services.order.client.ProductClient;
import pl.piomin.services.order.event.OrderEventPublisher;
import pl.piomin.services.order.model.Account;
import pl.piomin.services.order.model.Customer;
import pl.piomin.services.order.model.CustomerType;
import pl.piomin.services.order.model.Order;
import pl.piomin.services.order.model.OrderStatus;
import pl.piomin.services.order.model.Product;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * HTTP API of order-service against a real PostgreSQL (Flyway schema): status codes, error bodies,
 * stored rows. The three other services and RabbitMQ are replaced by mocks; the real calls between
 * services are tested on the running stack (docs/testing.md).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@AutoConfigureRestTestClient
public class OrderControllerTest {

    @Autowired
    RestTestClient restClient;

    @Autowired
    JdbcTemplate jdbc;

    @MockitoBean
    ProductClient productClient;
    @MockitoBean
    CustomerClient customerClient;
    @MockitoBean
    AccountClient accountClient;
    @MockitoBean
    OrderEventPublisher eventPublisher;

    @Container
    static ConsulContainer consulContainer = new ConsulContainer("consul:1.15")
            .withConsulCommand("kv put config/order-service test=abc");

    // Throwaway PostgreSQL (same version as in docker-compose.yml); @ServiceConnection
    // points spring.datasource.* at it, and Flyway creates the schema.
    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:18.7-alpine");

    @BeforeAll
    static void init() {
        System.setProperty("spring.cloud.consul.port", consulContainer.getFirstMappedPort().toString());
        System.setProperty("spring.config.import", "optional:consul:localhost:" + consulContainer.getFirstMappedPort());
    }

    @BeforeEach
    void cleanDatabase() {
        jdbc.update("DELETE FROM orders");
        reset(productClient, customerClient, accountClient, eventPublisher);
    }

    private void givenCatalog(Customer customer) {
        when(productClient.findByIds(anyList())).thenAnswer(invocation -> {
            List<Long> ids = invocation.getArgument(0);
            List<Product> products = new ArrayList<>();
            for (Long id : ids) {
                if (id <= 10) {
                    Product p = new Product();
                    p.setId(id);
                    p.setName("Test" + id);
                    p.setPrice((int) (id * 1000));
                    products.add(p);
                }
            }
            return products;
        });
        when(customerClient.findByIdWithAccounts(customer.getId())).thenReturn(customer);
    }

    private static Customer customer(long id, CustomerType type, int balance) {
        Customer c = new Customer();
        c.setId(id);
        c.setName("Customer" + id);
        c.setType(type);
        c.setAccounts(List.of(new Account(10 + id, "000" + id, balance)));
        return c;
    }

    private Order post(String json) {
        return restClient.post().uri("/").contentType(MediaType.APPLICATION_JSON).body(json)
                .exchange()
                .expectStatus().isOk()
                .returnResult(Order.class).getResponseBody();
    }

    @Test
    void createReadAndAcceptAnOrder() {
        givenCatalog(customer(2, CustomerType.REGULAR, 50_000));

        // Client-sent id, status, price and accountId are ignored: order-service computes them.
        Order order = post("""
                {"id":999,"customerId":2,"productIds":[1,3,1],"status":"DONE","price":1,"accountId":77}""");
        assertNotNull(order.getId());
        assertEquals(OrderStatus.ACCEPTED, order.getStatus());
        assertEquals(4750, order.getPrice());   // (1000 + 3000 + 1000) - 5 %
        assertEquals(12L, order.getAccountId());
        assertEquals(List.of(1L, 3L, 1L), order.getProductIds());
        verify(eventPublisher).publishOrderCreated(org.mockito.ArgumentMatchers.any(Order.class));

        Map<String, Object> row = jdbc.queryForMap("SELECT status, price, customer_id, account_id FROM orders WHERE id = ?", order.getId());
        assertEquals("ACCEPTED", row.get("status"));
        assertEquals(4750, row.get("price"));
        assertEquals(List.of(1L, 3L, 1L), jdbc.queryForList(
                "SELECT product_id FROM order_product WHERE order_id = ? ORDER BY position", Long.class, order.getId()));

        restClient.get().uri("/{id}", order.getId()).exchange()
                .expectStatus().isOk()
                .expectBody(Order.class).value(o -> assertEquals(4750, o.getPrice()));

        restClient.put().uri("/{id}", order.getId()).exchange()
                .expectStatus().isOk()
                .expectBody(Order.class).value(o -> assertEquals(OrderStatus.DONE, o.getStatus()));
        verify(accountClient).withdraw(12L, 4750);
        assertEquals("DONE", jdbc.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, order.getId()));

        // Accepting again is refused and does not withdraw a second time.
        restClient.put().uri("/{id}", order.getId()).exchange()
                .expectStatus().isEqualTo(409)
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.detail").value(String.class,
                        d -> assertEquals("Order " + order.getId() + " cannot be accepted: its status is DONE (only ACCEPTED orders can be accepted)", d));
        verify(accountClient, times(1)).withdraw(12L, 4750);

        // The completed order now gives 1 % loyalty discount on the next one.
        Order next = post("{\"customerId\":2,\"productIds\":[1]}");
        assertEquals(940, next.getPrice());
    }

    @Test
    void rejectedOrderCannotBeAccepted() {
        givenCatalog(customer(3, CustomerType.VIP, 100));

        Order order = post("{\"customerId\":3,\"productIds\":[5]}");
        assertEquals(OrderStatus.REJECTED, order.getStatus());

        restClient.put().uri("/{id}", order.getId()).exchange().expectStatus().isEqualTo(409);
        verify(accountClient, times(0)).withdraw(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyInt());
        assertEquals("REJECTED", jdbc.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, order.getId()));
    }

    @Test
    void concurrentAcceptsWithdrawOnlyOnce() throws Exception {
        givenCatalog(customer(1, CustomerType.NEW, 50_000));
        Order order = post("{\"customerId\":1,\"productIds\":[2]}");
        when(accountClient.withdraw(11L, 2000)).thenAnswer(invocation -> {
            Thread.sleep(300);   // keeps the order in PROCESSING while the other requests arrive
            return new Account(11L, "0001", 48_000);
        });

        Callable<Integer> accept = () -> restClient.put().uri("/{id}", order.getId()).exchange()
                .returnResult(String.class).getStatus().value();
        ExecutorService pool = Executors.newFixedThreadPool(5);
        List<Future<Integer>> results = pool.invokeAll(List.of(accept, accept, accept, accept, accept));
        pool.shutdown();

        List<Integer> statuses = new ArrayList<>();
        for (Future<Integer> f : results) statuses.add(f.get());
        assertEquals(1, statuses.stream().filter(s -> s == 200).count(), "statuses: " + statuses);
        assertEquals(4, statuses.stream().filter(s -> s == 409).count(), "statuses: " + statuses);
        verify(accountClient, times(1)).withdraw(11L, 2000);
        assertEquals("DONE", jdbc.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, order.getId()));
    }

    @Test
    void invalidRequestsAreRejectedWith400() {
        for (String body : List.of("{}", "{\"customerId\":1}", "{\"customerId\":1,\"productIds\":[]}",
                "{\"customerId\":1,\"productIds\":[null]}", "{\"productIds\":[1]}",
                "{\"customerId\":\"abc\",\"productIds\":[1]}", "not json")) {
            restClient.post().uri("/").contentType(MediaType.APPLICATION_JSON).body(body)
                    .exchange()
                    .expectStatus().isBadRequest()
                    .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON);
        }
        restClient.post().uri("/").contentType(MediaType.APPLICATION_JSON).body("{\"productIds\":[]}")
                .exchange()
                .expectBody()
                .jsonPath("$.errors.customerId").exists()
                .jsonPath("$.errors.productIds").exists();
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM orders", Integer.class));
    }

    @Test
    void unknownProductOrCustomerIsRejectedWith422AndNothingIsStored() {
        givenCatalog(customer(1, CustomerType.NEW, 50_000));

        restClient.post().uri("/").contentType(MediaType.APPLICATION_JSON).body("{\"customerId\":1,\"productIds\":[1,99]}")
                .exchange()
                .expectStatus().isEqualTo(422)
                .expectBody().jsonPath("$.detail").isEqualTo("Unknown product ids: [99]");

        when(customerClient.findByIdWithAccounts(42L)).thenThrow(feign.FeignException.errorStatus("CustomerClient#findByIdWithAccounts",
                feign.Response.builder().status(404).reason("Not Found").headers(Map.of())
                        .request(feign.Request.create(feign.Request.HttpMethod.GET, "/withAccounts/42", Map.of(), null,
                                java.nio.charset.StandardCharsets.UTF_8, null)).build()));
        restClient.post().uri("/").contentType(MediaType.APPLICATION_JSON).body("{\"customerId\":42,\"productIds\":[1]}")
                .exchange()
                .expectStatus().isEqualTo(422)
                .expectBody().jsonPath("$.detail").isEqualTo("Customer 42 not found");

        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM orders", Integer.class));
    }

    @Test
    void unknownOrderGives404() {
        restClient.get().uri("/{id}", 123456).exchange().expectStatus().isNotFound();
        restClient.put().uri("/{id}", 123456).exchange().expectStatus().isNotFound();
        restClient.get().uri("/{id}", "abc").exchange().expectStatus().isBadRequest();
    }

    @Test
    void databaseRefusesANegativePrice() {
        org.junit.jupiter.api.Assertions.assertThrows(org.springframework.dao.DataIntegrityViolationException.class,
                () -> jdbc.update("INSERT INTO orders (status, price, customer_id, account_id) VALUES ('ACCEPTED', -1, 1, 1)"));
        org.junit.jupiter.api.Assertions.assertThrows(org.springframework.dao.DataIntegrityViolationException.class,
                () -> jdbc.update("INSERT INTO orders (status, price, customer_id) VALUES ('ACCEPTED', 10, 1)"));
    }

    @Test
    void listsAllOrdersNewestFirst() {
        givenCatalog(customer(1, CustomerType.NEW, 50_000));
        Order first = post("{\"customerId\":1,\"productIds\":[1]}");
        Order second = post("{\"customerId\":1,\"productIds\":[2,2]}");
        restClient.get().uri("/").exchange()
                .expectStatus().isOk()
                .expectBody(Order[].class)
                .value(orders -> {
                    assertEquals(2, orders.length);
                    assertEquals(second.getId(), orders[0].getId());
                    assertEquals(first.getId(), orders[1].getId());
                    assertEquals(List.of(2L, 2L), orders[0].getProductIds());
                });
    }
}
