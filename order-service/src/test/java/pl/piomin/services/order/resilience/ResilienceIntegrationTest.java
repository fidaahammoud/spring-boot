package pl.piomin.services.order.resilience;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.http.Fault;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.openfeign.loadbalancer.FeignBlockingLoadBalancerClient;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.client.EntityExchangeResult;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import pl.piomin.services.order.event.OrderEventPublisher;
import pl.piomin.services.order.model.Order;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Resilience of order-service over REAL HTTP: the real Feign clients, Spring Cloud LoadBalancer,
 * Resilience4j configuration (application.yml, a few durations shortened below), controller and
 * PostgreSQL (Testcontainers). Each of the three other services is a WireMock server, which can
 * answer slowly, fail, cut the connection or be stopped (connection refused) and restarted.
 * Consul is disabled: the load balancer finds the WireMock servers through the simple discovery client.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.cloud.consul.enabled=false",
        "spring.cloud.consul.config.enabled=false",
        "spring.cloud.consul.discovery.enabled=false",
        // Shorter than in production so the test does not wait 10-15 s per scenario.
        "resilience4j.circuitbreaker.instances.product-service.wait-duration-in-open-state=2s",
        "resilience4j.circuitbreaker.instances.account-service.wait-duration-in-open-state=2s",
        "spring.cloud.openfeign.client.config.customer-service.read-timeout=1000",
        "resilience4j.bulkhead.instances.account-service.max-concurrent-calls=2",
})
@Testcontainers
@AutoConfigureRestTestClient
class ResilienceIntegrationTest {

    static final WireMockServer PRODUCT = start(0);
    static final WireMockServer CUSTOMER = start(0);
    static WireMockServer account = start(0);
    static WireMockServer product = PRODUCT;
    static final int PRODUCT_PORT = PRODUCT.port();
    static final int ACCOUNT_PORT = account.port();

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:18.7-alpine");

    @DynamicPropertySource
    static void services(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.discovery.client.simple.instances.product-service[0].uri", () -> "http://localhost:" + PRODUCT_PORT);
        registry.add("spring.cloud.discovery.client.simple.instances.customer-service[0].uri", () -> "http://localhost:" + CUSTOMER.port());
        registry.add("spring.cloud.discovery.client.simple.instances.account-service[0].uri", () -> "http://localhost:" + ACCOUNT_PORT);
    }

    @Autowired
    RestTestClient http;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    CircuitBreakerRegistry breakers;
    @Autowired
    MeterRegistry meters;
    @Autowired
    feign.Client feignClient;
    @MockitoBean
    OrderEventPublisher eventPublisher;

    static WireMockServer start(int port) {
        WireMockServer server = new WireMockServer(options().port(port).containerThreads(30));
        server.start();
        return server;
    }

    @AfterAll
    static void stopServers() {
        for (WireMockServer s : List.of(product, CUSTOMER, account))
            if (s.isRunning())
                s.stop();
    }

    @BeforeEach
    void healthyServices() {
        if (!product.isRunning())
            product = start(PRODUCT_PORT);
        if (!account.isRunning())
            account = start(ACCOUNT_PORT);
        for (WireMockServer s : List.of(product, CUSTOMER, account))
            s.resetAll();
        breakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
        jdbc.update("DELETE FROM orders");

        product.stubFor(post(urlEqualTo("/ids")).willReturn(okJson("""
                [{"id":1,"name":"Laptop","price":1000}]""")));
        CUSTOMER.stubFor(get(urlEqualTo("/withAccounts/1")).willReturn(okJson("""
                {"id":1,"name":"Alice","type":"NEW","accounts":[{"id":7,"number":"1234567890","balance":100000}]}""")));
        account.stubFor(put(urlPathMatching("/withdraw/7/.*")).willReturn(okJson("""
                {"id":7,"number":"1234567890","balance":99000}""")));
    }

    // ---------- helpers ----------

    private EntityExchangeResult<String> createOrder() {
        return http.post().uri("/").contentType(MediaType.APPLICATION_JSON).body("""
                {"customerId":1,"productIds":[1]}""").exchange().expectBody(String.class).returnResult();
    }

    private EntityExchangeResult<String> accept(long id) {
        return http.put().uri("/{id}", id).exchange().expectBody(String.class).returnResult();
    }

    private long acceptedOrder() {
        EntityExchangeResult<Order> r = http.post().uri("/").contentType(MediaType.APPLICATION_JSON)
                .body("""
                        {"customerId":1,"productIds":[1]}""").exchange()
                .expectStatus().isOk().expectBody(Order.class).returnResult();
        assertEquals("ACCEPTED", r.getResponseBody().getStatus().name());
        return r.getResponseBody().getId();
    }

    private String status(long orderId) {
        return jdbc.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, orderId);
    }

    private CircuitBreaker breaker(String name) {
        return breakers.circuitBreaker(name);
    }

    private static void awaitState(CircuitBreaker breaker, CircuitBreaker.State state) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        while (breaker.getState() != state && System.currentTimeMillis() < deadline)
            Thread.sleep(50);
        assertEquals(state, breaker.getState());
    }

    private static long timed(Runnable r) {
        long start = System.nanoTime();
        r.run();
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }

    // ---------- 1. normal operation ----------

    @Test
    void normalOperationCreatesAndPaysAnOrderWithOneWithdrawal() {
        long id = acceptedOrder();
        EntityExchangeResult<String> paid = accept(id);
        assertEquals(200, paid.getStatus().value());
        assertEquals("DONE", status(id));
        account.verify(1, putRequestedFor(urlEqualTo("/withdraw/7/1000")));   // NEW customer, no DONE order: no discount
        assertEquals(CircuitBreaker.State.CLOSED, breaker("product-service").getState());
    }

    // ---------- 2. dependency unavailable / 8. fallback ----------

    @Test
    void failingDependencyGivesAClear503AndNothingIsSaved() {
        product.stubFor(post(urlEqualTo("/ids")).willReturn(aResponse().withStatus(500)));
        EntityExchangeResult<String> r = createOrder();
        assertEquals(503, r.getStatus().value());
        assertThat(r.getResponseBody()).contains("product-service is unavailable (status 500)");
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM orders", Integer.class));
        product.verify(1, postRequestedFor(urlEqualTo("/ids")));   // an HTTP 5xx is not retried
    }

    @Test
    void unknownCustomerIsStill422AndDoesNotCountAsAFailure() {
        CUSTOMER.stubFor(get(urlEqualTo("/withAccounts/1")).willReturn(aResponse().withStatus(404)));
        for (int i = 0; i < 6; i++)
            assertEquals(422, createOrder().getStatus().value());
        assertEquals(CircuitBreaker.State.CLOSED, breaker("customer-service").getState());
        assertEquals(0, breaker("customer-service").getMetrics().getNumberOfFailedCalls());
    }

    // ---------- 7. retry, 3. circuit opens, 4. fast failure, 5. half-open, 6. recovery ----------

    @Test
    void stoppedServiceIsRetriedThenTheCircuitOpensFailsFastAndClosesAfterRecovery() throws Exception {
        product.stop();   // connection refused

        // 1st request: 3 attempts (connection refused is retried), all failed.
        EntityExchangeResult<String> first = createOrder();
        assertEquals(503, first.getStatus().value());
        assertEquals(3, breaker("product-service").getMetrics().getNumberOfFailedCalls());
        assertThat(meters.get("resilience4j.retry.calls").tag("name", "product-service").tag("kind", "failed_with_retry")
                .functionCounter().count()).isGreaterThanOrEqualTo(1);

        // 2nd request: attempts 4 and 5 fail -> 5 calls, 100 % failed -> OPEN.
        assertEquals(503, createOrder().getStatus().value());
        assertEquals(CircuitBreaker.State.OPEN, breaker("product-service").getState());

        // Fast failure: no connection attempt, a 503 that says why and when to retry.
        EntityExchangeResult<String>[] fast = new EntityExchangeResult[1];
        long ms = timed(() -> fast[0] = createOrder());
        assertEquals(503, fast[0].getStatus().value());
        assertThat(fast[0].getResponseBody()).contains("product-service is temporarily unavailable (circuit breaker open");
        assertEquals("2", fast[0].getResponseHeaders().getFirst("Retry-After"));
        assertThat(ms).isLessThan(500L);
        assertEquals(1d, meters.get("resilience4j.circuitbreaker.state").tag("name", "product-service").tag("state", "open").gauge().value());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM orders", Integer.class));

        // Recovery: the service comes back; after the wait the circuit lets test calls through.
        product = start(PRODUCT_PORT);
        product.stubFor(post(urlEqualTo("/ids")).willReturn(okJson("""
                [{"id":1,"name":"Laptop","price":1000}]""")));
        awaitState(breaker("product-service"), CircuitBreaker.State.HALF_OPEN);
        for (int i = 0; i < 3; i++)   // permitted-number-of-calls-in-half-open-state
            assertEquals(200, createOrder().getStatus().value());
        assertEquals(CircuitBreaker.State.CLOSED, breaker("product-service").getState());
        product.verify(3, postRequestedFor(urlEqualTo("/ids")));
        assertEquals(3, jdbc.queryForObject("SELECT count(*) FROM orders", Integer.class));
    }

    @Test
    void halfOpenTestCallsThatFailReopenTheCircuit() throws Exception {
        product.stubFor(post(urlEqualTo("/ids")).willReturn(aResponse().withStatus(503)));
        for (int i = 0; i < 5; i++)
            createOrder();
        assertEquals(CircuitBreaker.State.OPEN, breaker("product-service").getState());
        awaitState(breaker("product-service"), CircuitBreaker.State.HALF_OPEN);
        product.resetRequests();
        for (int i = 0; i < 3; i++)
            assertEquals(503, createOrder().getStatus().value());
        assertEquals(CircuitBreaker.State.OPEN, breaker("product-service").getState());
        product.verify(3, postRequestedFor(urlEqualTo("/ids")));   // only the permitted test calls
    }

    @Test
    void connectionCutAfterTheRequestWasSentIsNotRetried() {
        product.stubFor(post(urlEqualTo("/ids")).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
        assertEquals(503, createOrder().getStatus().value());
        product.verify(1, postRequestedFor(urlEqualTo("/ids")));
    }

    // ---------- 9. timeout ----------

    @Test
    void slowServiceIsCutByTheReadTimeoutAndNotRetried() {
        CUSTOMER.stubFor(get(urlEqualTo("/withAccounts/1")).willReturn(okJson("{}").withFixedDelay(4000)));
        EntityExchangeResult<String>[] r = new EntityExchangeResult[1];
        long ms = timed(() -> r[0] = createOrder());
        assertEquals(503, r[0].getStatus().value());
        assertThat(ms).isBetween(900L, 2500L);   // read-timeout 1 s (test value), not the 4 s of the stub
        CUSTOMER.verify(1, getRequestedFor(urlEqualTo("/withAccounts/1")));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM orders", Integer.class));
    }

    // ---------- 11. business correctness of the withdrawal ----------

    @Test
    void feignCallsGoThroughTheLoadBalancerAndTheSendOnceClient() {
        assertThat(feignClient).isInstanceOf(FeignBlockingLoadBalancerClient.class);
        assertThat(((FeignBlockingLoadBalancerClient) feignClient).getDelegate()).isInstanceOf(SendOnceFeignClient.class);
    }

    @Test
    void withdrawalIsNeverRetriedAndAnUnknownOutcomeLeavesTheOrderProcessing() {
        long id = acceptedOrder();
        account.stubFor(put(urlPathMatching("/withdraw/.*")).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
        assertEquals(503, accept(id).getStatus().value());
        account.verify(1, putRequestedFor(urlPathMatching("/withdraw/.*")));
        assertEquals("PROCESSING", status(id));   // maybe paid: never sent again automatically
        assertEquals(409, accept(id).getStatus().value());
        account.verify(1, putRequestedFor(urlPathMatching("/withdraw/.*")));
    }

    @Test
    void unreachableAccountServiceIsNotRetriedThenTheOrderIsPaidOnceAfterRecovery() throws Exception {
        long id = acceptedOrder();
        account.stop();
        assertEquals(503, accept(id).getStatus().value());
        assertEquals("ACCEPTED", status(id));   // not sent: can be accepted again
        assertEquals(1, breaker("account-service").getMetrics().getNumberOfFailedCalls(), "1 attempt, no retry");

        account = start(ACCOUNT_PORT);
        account.stubFor(put(urlPathMatching("/withdraw/7/.*")).willReturn(okJson("""
                {"id":7,"number":"1234567890","balance":99050}""")));
        assertEquals(200, accept(id).getStatus().value());
        assertEquals("DONE", status(id));
        assertEquals(409, accept(id).getStatus().value());   // never paid twice
        account.verify(1, putRequestedFor(urlPathMatching("/withdraw/.*")));
    }

    @Test
    void openAccountCircuitKeepsOrdersAcceptedWithoutCallingAccountService() throws Exception {
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < 6; i++)
            ids.add(acceptedOrder());
        account.stubFor(put(urlPathMatching("/withdraw/.*")).willReturn(aResponse().withStatus(500)));
        for (int i = 0; i < 5; i++)
            assertEquals(503, accept(ids.get(i)).getStatus().value());
        assertEquals(CircuitBreaker.State.OPEN, breaker("account-service").getState());

        account.resetRequests();
        EntityExchangeResult<String> refused = accept(ids.get(5));
        assertEquals(503, refused.getStatus().value());
        assertThat(refused.getResponseBody()).contains("account-service is temporarily unavailable (circuit breaker open");
        account.verify(0, putRequestedFor(urlPathMatching("/withdraw/.*")));
        for (long id : ids)
            assertEquals("ACCEPTED", status(id));   // 500 = answered, nothing withdrawn; open = not sent
    }

    @Test
    void notEnoughFundsNeverOpensTheAccountCircuit() {
        account.stubFor(put(urlPathMatching("/withdraw/.*")).willReturn(aResponse().withStatus(409)));
        for (int i = 0; i < 6; i++)
            assertEquals(409, accept(acceptedOrder()).getStatus().value());
        assertEquals(CircuitBreaker.State.CLOSED, breaker("account-service").getState());
    }

    // ---------- 10. bulkhead ----------

    @Test
    void bulkheadLimitsConcurrentWithdrawalsAndRejectedOrdersStayAccepted() throws Exception {
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < 6; i++)
            ids.add(acceptedOrder());
        account.stubFor(put(urlPathMatching("/withdraw/.*")).willReturn(okJson("""
                {"id":7,"number":"1234567890","balance":1}""").withFixedDelay(1500)));

        ExecutorService pool = Executors.newFixedThreadPool(ids.size());
        try {
            List<Future<EntityExchangeResult<String>>> results = new ArrayList<>();
            for (long id : ids)
                results.add(pool.submit((Callable<EntityExchangeResult<String>>) () -> accept(id)));
            int ok = 0, rejected = 0;
            for (Future<EntityExchangeResult<String>> f : results) {
                EntityExchangeResult<String> r = f.get(20, TimeUnit.SECONDS);
                if (r.getStatus().value() == 200)
                    ok++;
                else {
                    assertEquals(503, r.getStatus().value());
                    assertThat(r.getResponseBody()).contains("account-service is overloaded");
                    assertNull(r.getResponseHeaders().getFirst("Retry-After"));
                    rejected++;
                }
            }
            assertEquals(2, ok, "max-concurrent-calls (test value 2)");
            assertEquals(4, rejected);
        } finally {
            pool.shutdownNow();
        }
        account.verify(2, putRequestedFor(urlPathMatching("/withdraw/.*")));
        Map<String, Long> byStatus = new java.util.HashMap<>();
        for (long id : ids)
            byStatus.merge(status(id), 1L, Long::sum);
        assertEquals(Map.of("DONE", 2L, "ACCEPTED", 4L), byStatus);   // rejected = not sent, retryable later
        assertEquals(CircuitBreaker.State.CLOSED, breaker("account-service").getState());
        assertEquals(0, breaker("account-service").getMetrics().getNumberOfFailedCalls());
    }

}
