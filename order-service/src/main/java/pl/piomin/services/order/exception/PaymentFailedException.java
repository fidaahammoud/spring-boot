package pl.piomin.services.order.exception;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/** account-service refused the withdrawal (not enough funds, account deleted): 409 Conflict. */
public class PaymentFailedException extends ErrorResponseException {

    public PaymentFailedException(String message) {
        super(HttpStatus.CONFLICT, ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, message), null);
    }

}
