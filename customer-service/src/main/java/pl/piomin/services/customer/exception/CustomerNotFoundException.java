package pl.piomin.services.customer.exception;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/** No customer with the requested id: 404 Not Found. */
public class CustomerNotFoundException extends ErrorResponseException {

    public CustomerNotFoundException(Long id) {
        super(HttpStatus.NOT_FOUND, ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "Customer " + id + " not found"), null);
    }

}
