package dev.orderinvoicesync.outbox;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import dev.orderinvoicesync.accounting.AccountingClient;
import dev.orderinvoicesync.accounting.DeliveryFailedException;

/**
 * Sends committed invoices to the accounting API: at least once, with the same Idempotency-Key every time.
 * Stateless (no mutable fields): any number of threads or instances can poll at the same time,
 * the database decides who gets which row.
 */
@Component
public class OutboxPoller {

    private static final Logger log = LoggerFactory.getLogger(OutboxPoller.class);
    private static final int MAX_ERROR_LENGTH = 500;

    private final OutboxRepository outbox;
    private final AccountingClient accounting;
    private final OutboxProperties properties;

    public OutboxPoller(OutboxRepository outbox, AccountingClient accounting, OutboxProperties properties) {
        this.outbox = outbox;
        this.accounting = accounting;
        this.properties = properties;
    }

    /** One round: claim due rows, send them in parallel, record the outcome. Returns the number of rows claimed. */
    public int pollOnce() {
        List<OutboxTask> tasks = outbox.claim(properties.batchSize(), properties.lease());
        if (tasks.isEmpty()) {
            return 0;
        }
        // One virtual thread per send: they wait on HTTP, not on CPU. close() waits until every send is done.
        // The batch size is the limit on parallel calls to the accounting API.
        try (ExecutorService senders = Executors.newThreadPerTaskExecutor(
                Thread.ofVirtual().name("outbox-send-", 0).factory())) {
            for (OutboxTask task : tasks) {
                senders.execute(() -> deliver(task));
            }
        }
        return tasks.size();
    }

    private void deliver(OutboxTask task) {
        try {
            accounting.send(task.idempotencyKey(), task.payload());
        } catch (DeliveryFailedException e) {
            recordFailure(task, e.getMessage(), e.retryable());
            return;
        } catch (RuntimeException e) {
            recordFailure(task, e.toString(), true);
            return;
        }
        if (outbox.markSent(task)) {
            log.info("Invoice {} sent (attempt {})", task.idempotencyKey(), task.attempts());
        } else {
            lostLease(task);
        }
    }

    private void recordFailure(OutboxTask task, String error, boolean retryable) {
        String shortError = error.length() > MAX_ERROR_LENGTH ? error.substring(0, MAX_ERROR_LENGTH) : error;
        if (!retryable || task.attempts() >= properties.maxAttempts()) {
            if (outbox.markFailed(task, shortError)) {
                log.error("Invoice {} FAILED after {} attempt(s), needs a person: {}",
                        task.idempotencyKey(), task.attempts(), shortError);
            } else {
                lostLease(task);
            }
            return;
        }
        Duration delay = Backoff.delay(task.attempts(), properties.backoffBase(), properties.backoffMax());
        if (outbox.scheduleRetry(task, delay, shortError)) {
            log.warn("Invoice {} attempt {} failed, next try in {} ms: {}",
                    task.idempotencyKey(), task.attempts(), delay.toMillis(), shortError);
        } else {
            lostLease(task);
        }
    }

    private void lostLease(OutboxTask task) {
        log.warn("Invoice {}: lease expired, another poller owns the row now (attempt {} not recorded)",
                task.idempotencyKey(), task.attempts());
    }
}
