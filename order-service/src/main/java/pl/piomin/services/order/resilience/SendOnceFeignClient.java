package pl.piomin.services.order.resilience;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;
import java.util.Set;

import feign.Client;
import feign.Request;
import feign.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.cloud.loadbalancer.support.LoadBalancerClientFactory;
import org.springframework.cloud.openfeign.loadbalancer.FeignBlockingLoadBalancerClient;
import org.springframework.cloud.openfeign.loadbalancer.LoadBalancerFeignRequestTransformer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * HTTP client of the Feign calls: the default JDK client ({@code HttpURLConnection}), except that
 * a request is never sent twice behind our back.
 * <p>
 * {@code HttpURLConnection} silently sends a request a second time when reading the answer fails
 * (e.g. the connection is reset after the request was sent), for every method but POST-with-
 * {@code sun.net.http.retryPost=false}, unless the request is written in streaming mode. For
 * {@code PUT /withdraw} that means paying twice, invisible to the application, the retry
 * configuration and the circuit breaker (found by ResilienceIntegrationTest, docs/resilience.md).
 * <p>
 * Fix: request buffering is disabled (Feign streams requests with a body) and the connection of a
 * request without a body that is not GET/HEAD is put in fixed-length streaming mode with length 0
 * ({@code Content-Length: 0}). Feign cannot do that itself: it skips empty bodies and its
 * {@code Content-Length: 0} header is dropped by the JDK (restricted header). Feign configures the
 * connection in a package-private method, so {@link #getConnection} (called first, for the URL
 * only) learns the request from {@link #execute} through a thread-local.
 * GET/HEAD are left alone: an {@code HttpURLConnection} with output turns a GET into a POST, and
 * repeating a read is harmless.
 * <p>
 * Second half of the fix, JVM-wide: HTTP keep-alive is off ({@code http.keepAlive=false}, set in
 * OrderApplication.main). Otherwise a pooled connection already closed by the other service (it
 * restarted) fails only after the withdrawal was written: no longer resent, its outcome is unknown.
 * <p>
 * Replaces the bean of Spring Cloud's DefaultFeignLoadBalancerConfiguration (same load balancer
 * wrapper, other delegate); every Feign client of order-service uses it.
 */
public class SendOnceFeignClient extends Client.Default {

    private static final Set<Request.HttpMethod> READS = Set.of(Request.HttpMethod.GET, Request.HttpMethod.HEAD);

    private final ThreadLocal<Request> current = new ThreadLocal<>();

    public SendOnceFeignClient() {
        super(null, null, true);   // disableRequestBuffering = true: requests with a body are streamed
    }

    @Override
    public Response execute(Request request, Request.Options options) throws IOException {
        current.set(request);
        try {
            return super.execute(request, options);
        } finally {
            current.remove();
        }
    }

    @Override
    public HttpURLConnection getConnection(URL url) throws IOException {
        HttpURLConnection connection = super.getConnection(url);
        if (isBodylessWrite(current.get())) {
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(0);
        }
        return connection;
    }

    static boolean isBodylessWrite(Request request) {
        return request != null && !READS.contains(request.httpMethod())
                && (request.body() == null || request.body().length == 0);
    }

    @Configuration(proxyBeanMethods = false)
    static class Config {

        private static final Logger LOGGER = LoggerFactory.getLogger(SendOnceFeignClient.class);

        @Bean
        public Client feignClient(LoadBalancerClient loadBalancerClient, LoadBalancerClientFactory loadBalancerClientFactory,
                                  List<LoadBalancerFeignRequestTransformer> transformers) {
            if (!"false".equals(System.getProperty("http.keepAlive")))
                LOGGER.warn("http.keepAlive is not false: a payment sent on a stale pooled connection to account-service "
                        + "will end with an unknown outcome (order left in PROCESSING); start with -Dhttp.keepAlive=false");
            return new FeignBlockingLoadBalancerClient(new SendOnceFeignClient(), loadBalancerClient,
                    loadBalancerClientFactory, transformers);
        }

    }

}
