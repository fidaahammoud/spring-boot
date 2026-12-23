package pl.piomin.services.customer.exception;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/** A customer who still owns accounts cannot be deleted (they would be orphaned): 409 Conflict. */
public class CustomerHasAccountsException extends ErrorResponseException {

    public CustomerHasAccountsException(Long id, int accounts) {
        super(HttpStatus.CONFLICT, ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                "Customer " + id + " still has " + accounts + " account(s): delete them first"), null);
    }

}
