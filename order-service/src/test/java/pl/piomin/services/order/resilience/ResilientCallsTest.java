package pl.piomin.services.order.resilience;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import feign.FeignException;
import feign.Request;
import feign.Response;
import feign.RetryableException;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.RetryRegistry;
import io.github.resilience4j.springboot.bulkhead.autoconfigure.BulkheadAutoConfiguration;
import io.github.resilience4j.springboot.bulkhead.autoconfigure.BulkheadMetricsAutoConfiguration;
import io.github.resilience4j.springboot.circuitbreaker.autoconfigure.CircuitBreakerAutoConfiguration;
import io.github.resilience4j.springboot.circuitbreaker.autoconfigure.CircuitBreakerMetricsAutoConfiguration;
import io.github.resilience4j.springboot.retry.autoconfigure.RetryAutoConfiguration;
import io.github.resilience4j.springboot.retry.autoconfigure.RetryMetricsAutoConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Resilience4j behaviour of order-service with the REAL configuration (src/main/resources/application.yml
 * loaded into the Resilience4j auto-configuration), without HTTP: the "remote call" is a Supplier that
 * throws the exceptions Feign throws. The same behaviour over real HTTP is in ResilienceIntegrationTest.
 */
@ExtendWith(OutputCaptureExtension.class)
class ResilientCallsTest {

    private static final Request REQUEST = Request.create(Request.HttpMethod.POST, "http://product-service/ids", Map.of(), null,
            StandardCharsets.UTF_8, null);

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(ctx -> ctx.getEnvironment().getPropertySources().addLast(applicationYml()))
            .withConfiguration(AutoConfigurations.of(CircuitBreakerAutoConfiguration.class, RetryAutoConfiguration.class,
                    BulkheadAutoConfiguration.class, CircuitBreakerMetricsAutoConfiguration.class,
                    RetryMetricsAutoConfiguration.class, BulkheadMetricsAutoConfiguration.class))
            .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
            .withUserConfiguration(ResilientCalls.class, ResilienceEventLogging.class);

    /** First document of application.yml (the others are profile-specific). */
    private static PropertySource<?> applicationYml() {
        try {
            return new YamlPropertySourceLoader().load("application.yml", new ClassPathResource("application.yml")).getFirst();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------- Feign failures, as OrderService receives them ----------

    static RetryableException connectionRefused() {
        return new RetryableException(-1, "Connection refused", Request.HttpMethod.POST, new ConnectException("Connection refused"),
                (Long) null, REQUEST);
    }

    static RetryableException readTimeout() {
        return new RetryableException(-1, "Read timed out", Request.HttpMethod.POST, new SocketTimeoutException("Read timed out"),
                (Long) null, REQUEST);
    }

    static FeignException status(int status) {
        Response response = Response.builder().status(status).reason("x").request(REQUEST).headers(Map.of())
                .body("{}", StandardCharsets.UTF_8).build();
        return FeignException.errorStatus("ProductClient#findByIds", response);
    }

    /** A remote call that counts its invocations and throws the given failures in turn, then succeeds. */
    static final class FakeCall implements Supplier<String> {
        final AtomicInteger invocations = new AtomicInteger();
        private final List<RuntimeException> failures;

        FakeCall(RuntimeException... failures) {
            this.failures = List.of(failures);
        }

        @Override
        public String get() {
            int n = invocations.getAndIncrement();
            if (n < failures.size())
                throw failures.get(n);
            return "ok";
        }
    }

    static FakeCall alwaysFailing(RuntimeException failure) {
        return new FakeCall(java.util.Collections.nCopies(1000, failure).toArray(RuntimeException[]::new));
    }

    // ---------- configuration ----------

    @Test
    void oneConfiguredInstancePerDependency() {
        runner.run(ctx -> {
            CircuitBreakerRegistry breakers = ctx.getBean(CircuitBreakerRegistry.class);
            assertThat(breakers.getAllCircuitBreakers()).extracting(CircuitBreaker::getName)
                    .containsExactlyInAnyOrder("product-service", "customer-service", "account-service");
            var product = breakers.circuitBreaker("product-service").getCircuitBreakerConfig();
            assertEquals(10, product.getSlidingWindowSize());
            assertEquals(5, product.getMinimumNumberOfCalls());
            assertEquals(50f, product.getFailureRateThreshold());
            assertEquals(80f, product.getSlowCallRateThreshold());
            assertEquals(Duration.ofSeconds(2), product.getSlowCallDurationThreshold());
            assertEquals(10_000L, product.getWaitIntervalFunctionInOpenState().apply(1));
            assertEquals(3, product.getPermittedNumberOfCallsInHalfOpenState());
            assertTrue(product.isAutomaticTransitionFromOpenToHalfOpenEnabled());
            var account = breakers.circuitBreaker("account-service").getCircuitBreakerConfig();
            assertEquals(Duration.ofSeconds(5), account.getSlowCallDurationThreshold());
            assertEquals(15_000L, account.getWaitIntervalFunctionInOpenState().apply(1));

            // Retry only for the two reads; never an account-service (withdrawal) instance.
            assertThat(ctx.getBean(RetryRegistry.class).getAllRetries()).extracting(r -> r.getName())
                    .containsExactlyInAnyOrder("product-service", "customer-service");
            var retry = ctx.getBean(RetryRegistry.class).retry("product-service").getRetryConfig();
            assertEquals(3, retry.getMaxAttempts());

            BulkheadRegistry bulkheads = ctx.getBean(BulkheadRegistry.class);
            assertEquals(20, bulkheads.bulkhead("product-service").getBulkheadConfig().getMaxConcurrentCalls());
            assertEquals(20, bulkheads.bulkhead("customer-service").getBulkheadConfig().getMaxConcurrentCalls());
            assertEquals(10, bulkheads.bulkhead("account-service").getBulkheadConfig().getMaxConcurrentCalls());
        });
    }

    @Test
    void metricsAreRegisteredForEveryInstance() {
        runner.run(ctx -> {
            MeterRegistry meters = ctx.getBean(MeterRegistry.class);
            for (String service : List.of("product-service", "customer-service", "account-service")) {
                assertNotNull(meters.find("resilience4j.circuitbreaker.state").tag("name", service).tag("state", "closed").gauge(), service);
                assertNotNull(meters.find("resilience4j.bulkhead.available.concurrent.calls").tag("name", service).gauge(), service);
            }
            assertNotNull(meters.find("resilience4j.retry.calls").tag("name", "product-service").functionCounter());
        });
    }

    // ---------- retry ----------

    @Test
    void connectionFailureIsRetriedUpToThreeAttempts() {
        runner.run(ctx -> {
            ResilientCalls calls = ctx.getBean(ResilientCalls.class);
            FakeCall twoFailures = new FakeCall(connectionRefused(), connectionRefused());
            assertEquals("ok", calls.idempotent("product-service", twoFailures));
            assertEquals(3, twoFailures.invocations.get());

            FakeCall down = alwaysFailing(connectionRefused());
            assertThrows(RetryableException.class, () -> calls.idempotent("customer-service", down));
            assertEquals(3, down.invocations.get(), "max-attempts is 3");
        });
    }

    @Test
    void connectTimeoutIsRetriedButReadTimeoutAndHttpErrorsAreNot() {
        runner.run(ctx -> {
            ResilientCalls calls = ctx.getBean(ResilientCalls.class);
            FakeCall connectTimeout = new FakeCall(new RetryableException(-1, "Connect timed out", Request.HttpMethod.POST,
                    new SocketTimeoutException("Connect timed out"), (Long) null, REQUEST));
            assertEquals("ok", calls.idempotent("product-service", connectTimeout));
            assertEquals(2, connectTimeout.invocations.get());

            CircuitBreaker breaker = ctx.getBean(CircuitBreakerRegistry.class).circuitBreaker("product-service");
            for (RuntimeException notRetried : List.of(readTimeout(), status(503), status(500), status(404), status(400))) {
                breaker.reset();   // this test is about retries: keep the circuit closed
                FakeCall call = alwaysFailing(notRetried);
                assertThrows(FeignException.class, () -> calls.idempotent("product-service", call));
                assertEquals(1, call.invocations.get(), notRetried.toString());
            }
        });
    }

    @Test
    void exponentialBackoffWaitsBetweenAttempts() {
        runner.run(ctx -> {
            ResilientCalls calls = ctx.getBean(ResilientCalls.class);
            long start = System.nanoTime();
            assertThrows(RetryableException.class, () -> calls.idempotent("product-service", alwaysFailing(connectionRefused())));
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            // 200 ms then 400 ms, each +/- 50 %: between 300 ms and 900 ms in total.
            assertThat(elapsedMs).isBetween(300L, 1500L);
        });
    }

    @Test
    void writesAreNeverRetried() {
        runner.run(ctx -> {
            ResilientCalls calls = ctx.getBean(ResilientCalls.class);
            FakeCall withdraw = alwaysFailing(connectionRefused());
            assertThrows(RetryableException.class, () -> calls.once("account-service", withdraw));
            assertEquals(1, withdraw.invocations.get());
        });
    }

    // ---------- circuit breaker ----------

    @Test
    void repeatedFailuresOpenTheCircuitThenCallsFailFast(CapturedOutput output) {
        runner.run(ctx -> {
            ResilientCalls calls = ctx.getBean(ResilientCalls.class);
            CircuitBreaker breaker = ctx.getBean(CircuitBreakerRegistry.class).circuitBreaker("account-service");
            FakeCall withdraw = alwaysFailing(status(500));
            for (int i = 0; i < 5; i++)
                assertThrows(FeignException.class, () -> calls.once("account-service", withdraw));
            assertEquals(CircuitBreaker.State.OPEN, breaker.getState(), "5 failures out of 5 >= 50 %");

            long start = System.nanoTime();
            CallNotPermittedException e = assertThrows(CallNotPermittedException.class, () -> calls.once("account-service", withdraw));
            assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)).isLessThan(100L);
            assertEquals(5, withdraw.invocations.get(), "the open circuit did not call account-service");
            assertEquals(Duration.ofSeconds(15), calls.openStateWait(e));
            assertThat(output).contains("Circuit breaker 'account-service' State transition from CLOSED to OPEN");
        });
    }

    @Test
    void eachRetriedAttemptCountsAndAnOpenCircuitIsNotRetried() {
        runner.run(ctx -> {
            ResilientCalls calls = ctx.getBean(ResilientCalls.class);
            FakeCall down = alwaysFailing(connectionRefused());
            assertThrows(RetryableException.class, () -> calls.idempotent("product-service", down));   // 3 attempts
            // 4th and 5th attempts fail: 5 calls, 100 % failed -> OPEN; the 3rd attempt of this request
            // is refused by the open circuit, and that refusal is not retried.
            assertThrows(CallNotPermittedException.class, () -> calls.idempotent("product-service", down));
            assertEquals(5, down.invocations.get());
            assertEquals(CircuitBreaker.State.OPEN, ctx.getBean(CircuitBreakerRegistry.class).circuitBreaker("product-service").getState());
            assertThrows(CallNotPermittedException.class, () -> calls.idempotent("product-service", down));
            assertEquals(5, down.invocations.get(), "an open circuit does not call the service");
        });
    }

    @Test
    void clientErrorsNeverOpenTheCircuit() {
        runner.run(ctx -> {
            ResilientCalls calls = ctx.getBean(ResilientCalls.class);
            CircuitBreaker breaker = ctx.getBean(CircuitBreakerRegistry.class).circuitBreaker("account-service");
            for (int i = 0; i < 20; i++) {   // "not enough funds" (409), "account deleted" (404)
                int status = i % 2 == 0 ? 409 : 404;
                assertThrows(FeignException.class, () -> calls.once("account-service", alwaysFailing(status(status))));
            }
            assertEquals(CircuitBreaker.State.CLOSED, breaker.getState());
            assertEquals(0, breaker.getMetrics().getNumberOfFailedCalls());
        });
    }

    @Test
    void halfOpenAfterTheWaitThenClosedWhenTheServiceRecovered(CapturedOutput output) {
        runner.withPropertyValues("resilience4j.circuitbreaker.instances.product-service.wait-duration-in-open-state=300ms")
                .run(ctx -> {
                    ResilientCalls calls = ctx.getBean(ResilientCalls.class);
                    CircuitBreaker breaker = ctx.getBean(CircuitBreakerRegistry.class).circuitBreaker("product-service");
                    openCircuit(calls);
                    assertEquals(CircuitBreaker.State.OPEN, breaker.getState());

                    awaitState(breaker, CircuitBreaker.State.HALF_OPEN);   // automatic transition, no call needed
                    FakeCall recovered = new FakeCall();
                    for (int i = 0; i < 3; i++)   // permitted-number-of-calls-in-half-open-state
                        assertEquals("ok", calls.idempotent("product-service", recovered));
                    assertEquals(CircuitBreaker.State.CLOSED, breaker.getState());
                    assertEquals(3, recovered.invocations.get());
                    assertThat(output).contains("State transition from OPEN to HALF_OPEN", "State transition from HALF_OPEN to CLOSED");
                });
    }

    @Test
    void halfOpenGoesBackToOpenWhenTheServiceIsStillDown() {
        runner.withPropertyValues("resilience4j.circuitbreaker.instances.product-service.wait-duration-in-open-state=300ms")
                .run(ctx -> {
                    ResilientCalls calls = ctx.getBean(ResilientCalls.class);
                    CircuitBreaker breaker = ctx.getBean(CircuitBreakerRegistry.class).circuitBreaker("product-service");
                    openCircuit(calls);
                    awaitState(breaker, CircuitBreaker.State.HALF_OPEN);
                    FakeCall stillDown = alwaysFailing(status(503));
                    for (int i = 0; i < 3; i++)
                        assertThrows(FeignException.class, () -> calls.idempotent("product-service", stillDown));
                    assertEquals(CircuitBreaker.State.OPEN, breaker.getState());
                    assertEquals(3, stillDown.invocations.get(), "only the permitted test calls reached the service");
                    assertThrows(CallNotPermittedException.class, () -> calls.idempotent("product-service", stillDown));
                });
    }

    @Test
    void slowCallsOpenTheCircuit() {
        runner.withPropertyValues("resilience4j.circuitbreaker.instances.product-service.slow-call-duration-threshold=50ms")
                .run(ctx -> {
                    ResilientCalls calls = ctx.getBean(ResilientCalls.class);
                    Supplier<String> slow = () -> {
                        sleep(80);
                        return "late";
                    };
                    for (int i = 0; i < 5; i++)
                        assertEquals("late", calls.idempotent("product-service", slow), "slow calls still return their result");
                    CircuitBreaker breaker = ctx.getBean(CircuitBreakerRegistry.class).circuitBreaker("product-service");
                    assertEquals(CircuitBreaker.State.OPEN, breaker.getState());
                    assertEquals(100f, breaker.getMetrics().getSlowCallRate());
                });
    }

    @Test
    void dependenciesHaveIndependentCircuits() {
        runner.run(ctx -> {
            ResilientCalls calls = ctx.getBean(ResilientCalls.class);
            openCircuit(calls);
            assertEquals("ok", calls.idempotent("customer-service", new FakeCall()));
            assertEquals("ok", calls.once("account-service", new FakeCall()));
            CircuitBreakerRegistry breakers = ctx.getBean(CircuitBreakerRegistry.class);
            assertEquals(CircuitBreaker.State.OPEN, breakers.circuitBreaker("product-service").getState());
            assertEquals(CircuitBreaker.State.CLOSED, breakers.circuitBreaker("customer-service").getState());
        });
    }

    // ---------- bulkhead ----------

    @Test
    void bulkheadRejectsCallsAboveTheLimitWithoutOpeningTheCircuit() throws Exception {
        runner.run(ctx -> {
            ResilientCalls calls = ctx.getBean(ResilientCalls.class);
            CountDownLatch release = new CountDownLatch(1);
            CountDownLatch started = new CountDownLatch(10);
            Supplier<String> blocked = () -> {
                started.countDown();
                await(release);
                return "ok";
            };
            ExecutorService pool = Executors.newFixedThreadPool(10);
            try {
                List<Future<String>> running = new ArrayList<>();
                for (int i = 0; i < 10; i++)   // max-concurrent-calls of account-service
                    running.add(pool.submit(() -> calls.once("account-service", blocked)));
                assertTrue(started.await(5, TimeUnit.SECONDS));

                long start = System.nanoTime();
                assertThrows(BulkheadFullException.class, () -> calls.once("account-service", () -> "11th"));
                long waitedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
                assertThat(waitedMs).isBetween(80L, 1000L);   // max-wait-duration 100 ms, then rejected

                // The other dependencies are not affected by the full account-service bulkhead.
                assertEquals("ok", calls.idempotent("product-service", new FakeCall()));

                release.countDown();
                for (Future<String> f : running)
                    assertEquals("ok", f.get(5, TimeUnit.SECONDS));
                CircuitBreaker breaker = ctx.getBean(CircuitBreakerRegistry.class).circuitBreaker("account-service");
                assertEquals(0, breaker.getMetrics().getNumberOfFailedCalls(), "a rejection is not a failure of account-service");
                assertEquals("ok", calls.once("account-service", () -> "ok"), "permits are released");
            } finally {
                pool.shutdownNow();
            }
        });
    }

    // ---------- predicate ----------

    @Test
    void requestNotSentPredicate() {
        RequestNotSent predicate = new RequestNotSent();
        assertTrue(predicate.test(connectionRefused()));
        assertFalse(predicate.test(readTimeout()));
        assertFalse(predicate.test(status(503)));
        assertFalse(predicate.test(new ConnectException("not wrapped by Feign")));
        assertFalse(predicate.test(CallNotPermittedException.createCallNotPermittedException(CircuitBreaker.ofDefaults("x"))));
    }

    // ---------- helpers ----------

    private static void openCircuit(ResilientCalls calls) {
        FakeCall down = alwaysFailing(status(503));
        for (int i = 0; i < 5; i++)
            assertThrows(FeignException.class, () -> calls.idempotent("product-service", down));
    }

    private static void awaitState(CircuitBreaker breaker, CircuitBreaker.State state) {
        long deadline = System.currentTimeMillis() + 5000;
        while (breaker.getState() != state && System.currentTimeMillis() < deadline)
            sleep(20);
        assertEquals(state, breaker.getState());
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

}
