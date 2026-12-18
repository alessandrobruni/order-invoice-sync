package dev.orderinvoicesync.accounting;

/** The external accounting system. Implementations must send the same key on every retry of the same invoice. */
public interface AccountingClient {

    /**
     * Sends one invoice. Returns normally only when the other side has accepted it.
     *
     * @throws DeliveryFailedException with retryable() telling whether trying again can help
     */
    void send(String idempotencyKey, String invoiceJson);
}
