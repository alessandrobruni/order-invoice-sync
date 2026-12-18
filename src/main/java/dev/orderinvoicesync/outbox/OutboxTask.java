package dev.orderinvoicesync.outbox;

/**
 * One outbox row claimed by a poller. "attempts" is the value after the claim; the final update only applies
 * if it is still the same, so a poller whose lease ran out cannot overwrite the work of the next one.
 */
public record OutboxTask(long id, long invoiceId, String idempotencyKey, int attempts, String payload) {
}
