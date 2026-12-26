package pl.piomin.services.order.resilience;

import java.time.Duration;
import java.util.function.Supplier;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryRegistry;
import org.springframework.stereotype.Component;

/**
 * Runs a call to another service through the Resilience4j instance named after that service
 * (configured in application.yml under resilience4j.*.instances.&lt;service&gt;; see docs/resilience.md).
 * <p>
 * Order of the decorators, outermost first: bulkhead, retry, circuit breaker, call.
 * <ul>
 *   <li>The bulkhead is outermost: a rejected call (too many concurrent calls) is neither retried
 *       nor counted as a failure of the other service, and a permit is held for the whole call,
 *       retry waits included (the request thread is busy during them).</li>
 *   <li>The circuit breaker is innermost: every attempt is recorded, and an open circuit fails
 *       immediately with {@link CallNotPermittedException}, which is never retried.</li>
 * </ul>
 * The exceptions are not translated here: the caller knows what a failure means for its use case.
 */
@Component
public class ResilientCalls {

    private final CircuitBreakerRegistry circuitBreakers;
    private final RetryRegistry retries;
    private final BulkheadRegistry bulkheads;

    public ResilientCalls(CircuitBreakerRegistry circuitBreakers, RetryRegistry retries, BulkheadRegistry bulkheads) {
        this.circuitBreakers = circuitBreakers;
        this.retries = retries;
        this.bulkheads = bulkheads;
    }

    /** A call that is safe to repeat (a read): bulkhead, retry of transient failures, circuit breaker. */
    public <T> T idempotent(String service, Supplier<T> call) {
        Supplier<T> guarded = CircuitBreaker.decorateSupplier(circuitBreakers.circuitBreaker(service), call);
        guarded = Retry.decorateSupplier(retries.retry(service), guarded);
        return Bulkhead.decorateSupplier(bulkheads.bulkhead(service), guarded).get();
    }

    /**
     * A call that must never be repeated automatically (it changes data, e.g. withdraws money):
     * bulkhead and circuit breaker only, no retry.
     */
    public <T> T once(String service, Supplier<T> call) {
        Supplier<T> guarded = CircuitBreaker.decorateSupplier(circuitBreakers.circuitBreaker(service), call);
        return Bulkhead.decorateSupplier(bulkheads.bulkhead(service), guarded).get();
    }

    /** How long the circuit that refused a call stays open: the Retry-After of the 503 answer. */
    public Duration openStateWait(CallNotPermittedException e) {
        long millis = circuitBreakers.circuitBreaker(e.getCausingCircuitBreakerName())
                .getCircuitBreakerConfig().getWaitIntervalFunctionInOpenState().apply(1);
        return Duration.ofMillis(millis);
    }

}
