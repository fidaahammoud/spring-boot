package pl.piomin.services.customer.resilience;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.core.registry.EntryAddedEvent;
import io.github.resilience4j.core.registry.EntryRemovedEvent;
import io.github.resilience4j.core.registry.EntryReplacedEvent;
import io.github.resilience4j.core.registry.RegistryEventConsumer;
import io.github.resilience4j.retry.Retry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Logs what an operator needs to know, without one line per failed call: every circuit breaker
 * state change (OPEN = WARN, so it appears in the "Recent errors" panel and Loki alerts) and each
 * retry. Retries stop as soon as the circuit is open, so an outage logs a few lines, not thousands.
 * The Resilience4j auto-configuration applies these consumers to every instance of the registries.
 */
@Configuration(proxyBeanMethods = false)
public class ResilienceEventLogging {

    private static final Logger LOGGER = LoggerFactory.getLogger(ResilienceEventLogging.class);

    @Bean
    public RegistryEventConsumer<CircuitBreaker> circuitBreakerStateLogger() {
        return new RegistryEventConsumer<>() {
            @Override
            public void onEntryAddedEvent(EntryAddedEvent<CircuitBreaker> event) {
                CircuitBreaker breaker = event.getAddedEntry();
                breaker.getEventPublisher().onStateTransition(e -> {
                    switch (e.getStateTransition().getToState()) {
                        case OPEN, FORCED_OPEN -> LOGGER.warn("Circuit breaker '{}' {}: calls to {} fail fast for {} ms (failure rate {} %, slow calls {} %)",
                                e.getCircuitBreakerName(), e.getStateTransition(), e.getCircuitBreakerName(),
                                breaker.getCircuitBreakerConfig().getWaitIntervalFunctionInOpenState().apply(1),
                                breaker.getMetrics().getFailureRate(), breaker.getMetrics().getSlowCallRate());
                        default -> LOGGER.info("Circuit breaker '{}' {}", e.getCircuitBreakerName(), e.getStateTransition());
                    }
                });
            }

            @Override
            public void onEntryRemovedEvent(EntryRemovedEvent<CircuitBreaker> event) {
            }

            @Override
            public void onEntryReplacedEvent(EntryReplacedEvent<CircuitBreaker> event) {
            }
        };
    }

    @Bean
    public RegistryEventConsumer<Retry> retryLogger() {
        return new RegistryEventConsumer<>() {
            @Override
            public void onEntryAddedEvent(EntryAddedEvent<Retry> event) {
                event.getAddedEntry().getEventPublisher().onRetry(e -> LOGGER.info("Retry '{}': attempt {} failed ({}), next attempt in {} ms",
                        e.getName(), e.getNumberOfRetryAttempts(), e.getLastThrowable() != null ? e.getLastThrowable().toString() : "-",
                        e.getWaitInterval().toMillis()));
            }

            @Override
            public void onEntryRemovedEvent(EntryRemovedEvent<Retry> event) {
            }

            @Override
            public void onEntryReplacedEvent(EntryReplacedEvent<Retry> event) {
            }
        };
    }

}
