package pl.piomin.services.order.exception;

import java.time.Duration;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/** A service this one depends on did not answer or failed: 503 Service Unavailable. */
public class ServiceUnavailableException extends ErrorResponseException {

    public ServiceUnavailableException(String message, Throwable cause) {
        super(HttpStatus.SERVICE_UNAVAILABLE, ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, message), cause);
    }

    /** Also tells the client when to try again (Retry-After, in seconds): used when a circuit is open. */
    public ServiceUnavailableException(String message, Throwable cause, Duration retryAfter) {
        this(message, cause);
        getHeaders().set(HttpHeaders.RETRY_AFTER, Long.toString(Math.max(1, retryAfter.toSeconds())));
    }

}
