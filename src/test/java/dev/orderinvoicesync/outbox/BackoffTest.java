package dev.orderinvoicesync.outbox;

import java.time.Duration;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class BackoffTest {

    private static final Duration BASE = Duration.ofSeconds(1);
    private static final Duration MAX = Duration.ofMinutes(5);

    @Test
    void delayDoublesAfterEachFailure() {
        assertThat(Backoff.delay(1, BASE, MAX)).isEqualTo(Duration.ofSeconds(1));
        assertThat(Backoff.delay(2, BASE, MAX)).isEqualTo(Duration.ofSeconds(2));
        assertThat(Backoff.delay(3, BASE, MAX)).isEqualTo(Duration.ofSeconds(4));
        assertThat(Backoff.delay(4, BASE, MAX)).isEqualTo(Duration.ofSeconds(8));
    }

    @Test
    void delayStopsAtTheMaximum() {
        assertThat(Backoff.delay(10, BASE, MAX)).isEqualTo(MAX); // 512 s would be more than 5 min
        assertThat(Backoff.delay(1_000, BASE, MAX)).isEqualTo(MAX); // no overflow
    }

    @Test
    void zeroBaseMeansNoWait() {
        assertThat(Backoff.delay(3, Duration.ZERO, MAX)).isZero();
    }

    @Test
    void attemptsStartAtOne() {
        assertThatIllegalArgumentException().isThrownBy(() -> Backoff.delay(0, BASE, MAX));
    }
}
