package pl.piomin.services.account.exception;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/** Another account already has this number (account numbers are unique): 409 Conflict. */
public class DuplicateAccountNumberException extends ErrorResponseException {

    public DuplicateAccountNumberException(String number) {
        super(HttpStatus.CONFLICT, ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                "An account with number " + number + " already exists"), null);
    }

}
