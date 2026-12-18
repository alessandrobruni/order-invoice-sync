package dev.orderinvoicesync.outbox;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param batchSize   rows claimed per poll, sent in parallel
 * @param maxAttempts after this many failed sends the row becomes FAILED
 * @param backoffBase delay after the first failure; it doubles after each further failure
 * @param backoffMax  upper limit for the delay
 * @param lease       how long a claimed row stays invisible to other pollers
 */
@ConfigurationProperties(prefix = "app.outbox")
public record OutboxProperties(
        @DefaultValue("20") int batchSize,
        @DefaultValue("5") int maxAttempts,
        @DefaultValue("1s") Duration backoffBase,
        @DefaultValue("5m") Duration backoffMax,
        @DefaultValue("30s") Duration lease) {

    public OutboxProperties {
        if (batchSize < 1 || maxAttempts < 1) {
            throw new IllegalArgumentException("app.outbox.batch-size and max-attempts must be at least 1");
        }
    }
}
