package pl.piomin.services.customer.resilience;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.function.Predicate;

import feign.RetryableException;

/**
 * Retry predicate (resilience4j.retry.configs.default.retry-exception-predicate): true only when the
 * HTTP request certainly never reached the other service, so repeating it cannot do anything twice:
 * connection refused, unknown host, no route, or a CONNECT timeout.
 * <p>
 * Everything else is NOT retried: an HTTP answer (4xx = business/validation error, 5xx = the
 * dependency already failed, possibly after its own retries), a READ timeout (the request was sent
 * and may be in progress: retrying a slow service only adds load), or an open circuit / full bulkhead.
 * <p>
 * Feign reports I/O errors as {@link RetryableException} whose cause is the JDK exception. The JDK
 * HTTP client reports both timeouts as {@link SocketTimeoutException}; only the message tells
 * "Connect timed out" from "Read timed out".
 */
public class RequestNotSent implements Predicate<Throwable> {

    @Override
    public boolean test(Throwable e) {
        return e instanceof RetryableException && isConnectionFailure(e.getCause());
    }

    /** True when the connection was never established (see the class comment). */
    public static boolean isConnectionFailure(Throwable cause) {
        if (cause instanceof ConnectException || cause instanceof UnknownHostException || cause instanceof NoRouteToHostException)
            return true;
        return cause instanceof SocketTimeoutException && cause.getMessage() != null
                && cause.getMessage().toLowerCase(Locale.ROOT).contains("connect");
    }

}
