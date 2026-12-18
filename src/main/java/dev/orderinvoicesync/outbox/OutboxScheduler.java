package dev.orderinvoicesync.outbox;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs the poller on a fixed delay: the next round starts only after the previous one has finished,
 * so one instance never overlaps with itself. Turned off in the tests, which call pollOnce() directly.
 */
@Component
@ConditionalOnProperty(prefix = "app.outbox", name = "scheduling-enabled", havingValue = "true", matchIfMissing = true)
public class OutboxScheduler {

    private final OutboxPoller poller;

    public OutboxScheduler(OutboxPoller poller) {
        this.poller = poller;
    }

    @Scheduled(fixedDelayString = "${app.outbox.poll-delay-ms:500}")
    public void poll() {
        poller.pollOnce();
    }
}
