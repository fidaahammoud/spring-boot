package pl.piomin.services.customer.exception;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/** account-service did not answer or failed: 503 Service Unavailable (instead of a generic 500). */
public class AccountServiceUnavailableException extends ErrorResponseException {

    public AccountServiceUnavailableException(Throwable cause) {
        super(HttpStatus.SERVICE_UNAVAILABLE, ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
                "account-service is unavailable"), cause);
    }

}
