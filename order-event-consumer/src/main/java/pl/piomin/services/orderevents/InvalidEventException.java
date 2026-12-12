package pl.piomin.services.orderevents;

/** The message cannot be processed whatever the number of retries: it goes to the dead-letter queue. */
public class InvalidEventException extends RuntimeException {

    public InvalidEventException(String message) {
        super(message);
    }

    public InvalidEventException(String message, Throwable cause) {
        super(message, cause);
    }
}
