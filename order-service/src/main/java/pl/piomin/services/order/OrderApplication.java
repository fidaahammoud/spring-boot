package pl.piomin.services.order;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.Bean;
import org.springframework.web.filter.CommonsRequestLoggingFilter;

@SpringBootApplication
@EnableFeignClients
public class OrderApplication {

    public static void main(String[] args) {
        // No HTTP keep-alive for the JDK client of the Feign calls (read once, before the first
        // connection: must stay the first line). A pooled connection that the other service closed
        // (restart) fails only once the withdrawal was written, so its outcome would be "unknown"
        // and the order stuck in PROCESSING; a new connection fails at connect instead (order back
        // to ACCEPTED). See SendOnceFeignClient and docs/resilience.md. Tests: surefire argLine.
        System.setProperty("http.keepAlive", "false");
        SpringApplication.run(OrderApplication.class, args);
    }

    @Bean
    public CommonsRequestLoggingFilter requestLoggingFilter() {
        CommonsRequestLoggingFilter loggingFilter = new CommonsRequestLoggingFilter();
        loggingFilter.setIncludePayload(true);
        loggingFilter.setIncludeHeaders(true);
        // Never write credentials to the logs (they are shipped to Loki).
        loggingFilter.setHeaderPredicate(header -> !header.equalsIgnoreCase("authorization")
                && !header.equalsIgnoreCase("cookie") && !header.equalsIgnoreCase("proxy-authorization"));
        loggingFilter.setMaxPayloadLength(1000);
        loggingFilter.setAfterMessagePrefix("REQ:");
        return loggingFilter;
    }

}
