package dev.orderinvoicesync.order;

/** The webhook body is not a valid order: answered with 400, the shop should not retry it. */
public class InvalidOrderException extends RuntimeException {

    public InvalidOrderException(String message) {
        super(message);
    }
}
