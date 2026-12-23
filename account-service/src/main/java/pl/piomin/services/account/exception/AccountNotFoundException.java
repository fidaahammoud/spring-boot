package pl.piomin.services.account.exception;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/** No account with the requested id: 404 Not Found. */
public class AccountNotFoundException extends ErrorResponseException {

    public AccountNotFoundException(Long id) {
        super(HttpStatus.NOT_FOUND, ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "Account " + id + " not found"), null);
    }

}
