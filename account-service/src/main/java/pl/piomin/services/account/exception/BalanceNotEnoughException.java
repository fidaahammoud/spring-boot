package pl.piomin.services.account.exception;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/** The account balance is lower than the requested withdrawal: 409 Conflict. */
public class BalanceNotEnoughException extends ErrorResponseException {

    public BalanceNotEnoughException(String message) {
        super(HttpStatus.CONFLICT, ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, message), null);
    }

}
