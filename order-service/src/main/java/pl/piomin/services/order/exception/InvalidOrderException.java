package pl.piomin.services.order.exception;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/** The order references data that does not exist or cannot be priced: 422 Unprocessable Content. */
public class InvalidOrderException extends ErrorResponseException {

    public InvalidOrderException(String message) {
        super(HttpStatus.UNPROCESSABLE_CONTENT, ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, message), null);
    }

}
