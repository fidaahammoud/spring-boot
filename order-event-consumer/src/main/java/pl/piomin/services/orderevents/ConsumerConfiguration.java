package pl.piomin.services.orderevents;

import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.mongodb.autoconfigure.MongoClientSettingsBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class ConsumerConfiguration {

    @Bean
    @ConditionalOnMissingBean
    Clock clock() {
        return Clock.systemUTC();
    }

    /**
     * Fail fast when MongoDB is unreachable. The driver's default server selection timeout is
     * 30 s per operation: with 5 attempts, one event would block the listener for minutes and
     * the health endpoint would hang. With 5 s, the retries (1+2+4+8 s backoff) end in ~40 s.
     */
    @Bean
    MongoClientSettingsBuilderCustomizer mongoTimeouts(
            @Value("${order-events.mongodb.server-selection-timeout:5s}") Duration serverSelectionTimeout,
            @Value("${order-events.mongodb.connect-timeout:3s}") Duration connectTimeout) {
        return builder -> builder
                .applyToClusterSettings(cluster -> cluster
                        .serverSelectionTimeout(serverSelectionTimeout.toMillis(), TimeUnit.MILLISECONDS))
                .applyToSocketSettings(socket -> socket
                        .connectTimeout(connectTimeout.toMillis(), TimeUnit.MILLISECONDS));
    }
}
