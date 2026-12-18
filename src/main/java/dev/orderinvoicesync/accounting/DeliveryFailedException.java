package dev.orderinvoicesync.accounting;

/**
 * The accounting API did not accept the invoice.
 * Retryable: timeouts, connection errors, 5xx, 408, 429. Not retryable: other 4xx (our request is wrong,
 * sending it again gives the same answer).
 */
public class DeliveryFailedException extends RuntimeException {

    private final boolean retryable;

    public DeliveryFailedException(String message, boolean retryable, Throwable cause) {
        super(message, cause);
        this.retryable = retryable;
    }

    public boolean retryable() {
        return retryable;
    }
}
