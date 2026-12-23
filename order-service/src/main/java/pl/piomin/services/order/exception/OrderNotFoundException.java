package pl.piomin.services.order.exception;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/** No order with the requested id: 404 Not Found. */
public class OrderNotFoundException extends ErrorResponseException {

    public OrderNotFoundException(Long id) {
        super(HttpStatus.NOT_FOUND, ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "Order " + id + " not found"), null);
    }

}
