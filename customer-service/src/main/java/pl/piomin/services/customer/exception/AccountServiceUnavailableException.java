package pl.piomin.services.customer.exception;

import java.time.Duration;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/** account-service did not answer or failed: 503 Service Unavailable (instead of a generic 500). */
public class AccountServiceUnavailableException extends ErrorResponseException {

    public AccountServiceUnavailableException(Throwable cause) {
        this("account-service is unavailable", cause);
    }

    public AccountServiceUnavailableException(String message, Throwable cause) {
        super(HttpStatus.SERVICE_UNAVAILABLE, ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, message), cause);
    }

    /** Circuit breaker open: also tells the client when to try again (Retry-After, in seconds). */
    public AccountServiceUnavailableException(String message, Throwable cause, Duration retryAfter) {
        this(message, cause);
        getHeaders().set(HttpHeaders.RETRY_AFTER, Long.toString(Math.max(1, retryAfter.toSeconds())));
    }

}
