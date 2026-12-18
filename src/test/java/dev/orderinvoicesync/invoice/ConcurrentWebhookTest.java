package dev.orderinvoicesync.invoice;

import java.util.List;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import dev.orderinvoicesync.IntegrationTest;
import dev.orderinvoicesync.TestOrders;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * "The same order arrives twice" and "two requests create invoices at the same time":
 * real HTTP requests, started together, against a real PostgreSQL.
 */
class ConcurrentWebhookTest extends IntegrationTest {

    @Test
    void sameOrderFromTenThreadsAtOnceCreatesOneInvoice() throws Exception {
        String order = TestOrders.json("shop-a", "1001");

        List<Integer> statuses = runConcurrently(10, thread -> postOrder(order).getStatusCode().value());

        // One request created the invoice (201), the other nine were recognised as duplicates (200).
        assertThat(statuses).filteredOn(status -> status == 201).hasSize(1);
        assertThat(statuses).filteredOn(status -> status == 200).hasSize(9);
        assertThat(countRows("order_inbox")).isEqualTo(1);
        assertThat(countRows("invoice")).isEqualTo(1);
        assertThat(countRows("outbox")).isEqualTo(1);
    }

    @Test
    void fiftyOrdersFromTenThreadsGetNumbersOneToFiftyWithoutGaps() throws Exception {
        runConcurrently(10, thread -> {
            for (int k = 0; k < 5; k++) {
                String orderId = "order-" + (thread * 5 + k);
                assertThat(postOrder(TestOrders.json("shop-a", orderId)).getStatusCode().value()).isEqualTo(201);
            }
            return null;
        });

        List<Integer> numbers = jdbc.sql("SELECT seq FROM invoice ORDER BY seq").query(Integer.class).list();
        assertThat(numbers).containsExactlyElementsOf(IntStream.rangeClosed(1, 50).boxed().toList());
        assertThat(jdbc.sql("SELECT count(DISTINCT number) FROM invoice").query(Integer.class).single()).isEqualTo(50);
        assertThat(countRows("outbox")).isEqualTo(50);
    }
}
