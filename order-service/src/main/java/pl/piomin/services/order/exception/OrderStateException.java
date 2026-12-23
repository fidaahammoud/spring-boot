package pl.piomin.services.order.exception;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/** The operation is not allowed in the order's current status: 409 Conflict. */
public class OrderStateException extends ErrorResponseException {

    public OrderStateException(String message) {
        super(HttpStatus.CONFLICT, ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, message), null);
    }

}
