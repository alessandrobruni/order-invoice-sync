package dev.orderinvoicesync.outbox;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.stubbing.Scenario;

import dev.orderinvoicesync.IntegrationTest;
import dev.orderinvoicesync.TestOrders;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * "The accounting system is down" and "two instances send at the same time":
 * the outbox poller against WireMock. Test settings: batch of 5, at most 3 attempts, no wait between retries,
 * read timeout 1 s.
 */
class OutboxDeliveryTest extends IntegrationTest {

    @Autowired
    private OutboxPoller poller;

    @Autowired
    private OutboxRepository outbox;

    @Test
    void twoPollersInParallelSendEveryInvoiceExactlyOnce() throws Exception {
        for (int i = 1; i <= 40; i++) {
            createInvoice("order-" + i);
        }
        stubAccountingApi(aResponse().withStatus(201));

        // Two threads stand in for two instances: every claim runs on its own connection and transaction,
        // so for PostgreSQL they are two independent clients.
        List<Integer> claimed = runConcurrently(2, instance -> drain());

        assertThat(claimed.get(0) + claimed.get(1)).as("rows claimed by both pollers together").isEqualTo(40);
        assertThat(jdbc.sql("SELECT count(*) FROM outbox WHERE status = 'SENT'").query(Integer.class).single())
                .isEqualTo(40);
        List<String> keys = ACCOUNTING_API.findAll(postRequestedFor(urlEqualTo("/invoices"))).stream()
                .map(request -> request.getHeader("Idempotency-Key"))
                .toList();
        assertThat(keys).hasSize(40).doesNotHaveDuplicates();
    }

    @Test
    void timeoutThenServerErrorThenSuccessSendsTheSameKeyEveryTime() {
        String number = createInvoice("order-1");
        // 1st call: booked on the other side, but the answer comes after our 1 s timeout. We cannot know it arrived.
        ACCOUNTING_API.stubFor(post(urlEqualTo("/invoices")).inScenario("flaky")
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(aResponse().withStatus(201).withFixedDelay(2_500))
                .willSetStateTo("answered too late"));
        // 2nd call: the service is down.
        ACCOUNTING_API.stubFor(post(urlEqualTo("/invoices")).inScenario("flaky")
                .whenScenarioStateIs("answered too late")
                .willReturn(aResponse().withStatus(503))
                .willSetStateTo("back up"));
        // 3rd call: it recognises the key and answers "already booked".
        ACCOUNTING_API.stubFor(post(urlEqualTo("/invoices")).inScenario("flaky")
                .whenScenarioStateIs("back up")
                .willReturn(aResponse().withStatus(200)));

        poller.pollOnce();
        assertThat(row(number)).returns("PENDING", OutboxRow::status).returns(1, OutboxRow::attempts);
        poller.pollOnce();
        assertThat(row(number)).returns("PENDING", OutboxRow::status).returns(2, OutboxRow::attempts);
        poller.pollOnce();

        assertThat(row(number)).returns("SENT", OutboxRow::status).returns(3, OutboxRow::attempts);
        ACCOUNTING_API.verify(3, postRequestedFor(urlEqualTo("/invoices")).withHeader("Idempotency-Key", equalTo(number)));
    }

    @Test
    void accountingApiAlwaysDownEndsInFailedAfterMaxAttempts() {
        String number = createInvoice("order-1");
        stubAccountingApi(aResponse().withStatus(503));

        for (int i = 0; i < 3; i++) {
            poller.pollOnce();
        }

        OutboxRow row = row(number);
        assertThat(row.status()).isEqualTo("FAILED");
        assertThat(row.attempts()).isEqualTo(3);
        assertThat(row.lastError()).contains("503");
        // Dead letter: nobody picks it up again.
        assertThat(poller.pollOnce()).isZero();
        ACCOUNTING_API.verify(3, postRequestedFor(urlEqualTo("/invoices")));
    }

    @Test
    void clientErrorIsNotRetried() {
        String number = createInvoice("order-1");
        stubAccountingApi(aResponse().withStatus(422));

        poller.pollOnce();

        // Sending the same request again would get the same 422: FAILED at once.
        assertThat(row(number)).returns("FAILED", OutboxRow::status).returns(1, OutboxRow::attempts);
        assertThat(poller.pollOnce()).isZero();
        ACCOUNTING_API.verify(1, postRequestedFor(urlEqualTo("/invoices")));
    }

    @Test
    void rowOfACrashedPollerIsSentByAnotherAfterTheLeaseAndTheLateUpdateIsIgnored() throws Exception {
        String number = createInvoice("order-1");
        stubAccountingApi(aResponse().withStatus(201));

        // An instance claims the row and dies before sending: nothing else happens to the row.
        List<OutboxTask> claimedByCrashedInstance = outbox.claim(5, Duration.ofSeconds(1));
        assertThat(claimedByCrashedInstance).hasSize(1);
        assertThat(poller.pollOnce()).as("still leased").isZero();

        Thread.sleep(1_500);
        assertThat(poller.pollOnce()).as("lease over, claimed again").isEqualTo(1);
        assertThat(row(number)).returns("SENT", OutboxRow::status).returns(2, OutboxRow::attempts);

        // The crashed instance comes back and tries to record its old attempt: rejected (attempts changed).
        assertThat(outbox.markFailed(claimedByCrashedInstance.getFirst(), "late")).isFalse();
        assertThat(row(number).status()).isEqualTo("SENT");
    }

    private String createInvoice(String orderId) {
        assertThat(postOrder(TestOrders.json("shop-a", orderId)).getStatusCode().value()).isEqualTo(201);
        return jdbc.sql("SELECT number FROM invoice WHERE order_id = :orderId")
                .param("orderId", orderId)
                .query(String.class)
                .single();
    }

    private void stubAccountingApi(ResponseDefinitionBuilder response) {
        ACCOUNTING_API.stubFor(post(urlEqualTo("/invoices")).willReturn(response));
    }

    private int drain() {
        int total = 0;
        int claimed;
        while ((claimed = poller.pollOnce()) > 0) {
            total += claimed;
        }
        return total;
    }

    private OutboxRow row(String idempotencyKey) {
        return jdbc.sql("SELECT status, attempts, last_error FROM outbox WHERE idempotency_key = :key")
                .param("key", idempotencyKey)
                .query((rs, rowNum) -> new OutboxRow(rs.getString("status"), rs.getInt("attempts"),
                        rs.getString("last_error")))
                .single();
    }

    private record OutboxRow(String status, int attempts, String lastError) {
    }
}
