package dev.orderinvoicesync.outbox;

import java.time.Duration;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * SQL for the outbox. Times come from the database clock (now()), never from the JVM:
 * with several instances there is then only one clock to agree on.
 */
@Repository
public class OutboxRepository {

    private final JdbcClient jdbc;

    public OutboxRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Called inside the invoice transaction: the row exists only if the invoice does. */
    public void enqueue(long invoiceId, String idempotencyKey, String payload) {
        jdbc.sql("""
                        INSERT INTO outbox (invoice_id, payload, idempotency_key)
                        VALUES (:invoiceId, CAST(:payload AS jsonb), :idempotencyKey)
                        """)
                .param("invoiceId", invoiceId)
                .param("payload", payload)
                .param("idempotencyKey", idempotencyKey)
                .update();
    }

    /**
     * Claims up to batchSize due rows in one short statement (its own transaction).
     * FOR UPDATE SKIP LOCKED: rows another poller is claiming right now are skipped, not waited for.
     * The claim moves next_attempt_at forward by the lease, so after commit the other pollers do not see the rows;
     * if this instance dies while sending, the rows become due again when the lease ends.
     */
    public List<OutboxTask> claim(int batchSize, Duration lease) {
        return jdbc.sql("""
                        UPDATE outbox
                        SET attempts = attempts + 1,
                            next_attempt_at = now() + make_interval(secs => :leaseSeconds)
                        WHERE id IN (
                            SELECT id FROM outbox
                            WHERE status = 'PENDING' AND next_attempt_at <= now()
                            ORDER BY next_attempt_at, id
                            LIMIT :batchSize
                            FOR UPDATE SKIP LOCKED)
                        RETURNING id, invoice_id, idempotency_key, attempts, payload
                        """)
                .param("leaseSeconds", seconds(lease))
                .param("batchSize", batchSize)
                .query((rs, rowNum) -> new OutboxTask(
                        rs.getLong("id"),
                        rs.getLong("invoice_id"),
                        rs.getString("idempotency_key"),
                        rs.getInt("attempts"),
                        rs.getString("payload")))
                .list();
    }

    /** False if the lease ran out and another poller claimed the row in the meantime. */
    public boolean markSent(OutboxTask task) {
        return jdbc.sql("""
                        UPDATE outbox SET status = 'SENT', sent_at = now(), last_error = NULL
                        WHERE id = :id AND attempts = :attempts AND status = 'PENDING'
                        """)
                .param("id", task.id())
                .param("attempts", task.attempts())
                .update() == 1;
    }

    public boolean scheduleRetry(OutboxTask task, Duration delay, String error) {
        return jdbc.sql("""
                        UPDATE outbox SET next_attempt_at = now() + make_interval(secs => :delaySeconds),
                                          last_error = :error
                        WHERE id = :id AND attempts = :attempts AND status = 'PENDING'
                        """)
                .param("delaySeconds", seconds(delay))
                .param("error", error)
                .param("id", task.id())
                .param("attempts", task.attempts())
                .update() == 1;
    }

    /** Dead letter: the row stays in the table with its last error, for a person to look at. */
    public boolean markFailed(OutboxTask task, String error) {
        return jdbc.sql("""
                        UPDATE outbox SET status = 'FAILED', last_error = :error
                        WHERE id = :id AND attempts = :attempts AND status = 'PENDING'
                        """)
                .param("error", error)
                .param("id", task.id())
                .param("attempts", task.attempts())
                .update() == 1;
    }

    private static double seconds(Duration duration) {
        return duration.toMillis() / 1000.0;
    }
}
