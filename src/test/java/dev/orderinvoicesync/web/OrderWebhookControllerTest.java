package dev.orderinvoicesync.web;

import java.math.BigDecimal;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;

import dev.orderinvoicesync.IntegrationTest;
import dev.orderinvoicesync.TestOrders;
import dev.orderinvoicesync.web.OrderWebhookController.WebhookResponse;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

class OrderWebhookControllerTest extends IntegrationTest {

    @Autowired
    private JsonMapper jsonMapper;

    @Test
    void newOrderGets201AndOneTransactionWritesInvoiceLinesAndOutbox() {
        ResponseEntity<String> response = postOrder(TestOrders.json("shop-a", "1001"));

        assertThat(response.getStatusCode().value()).isEqualTo(201);
        WebhookResponse body = jsonMapper.readValue(response.getBody(), WebhookResponse.class);
        assertThat(body.duplicate()).isFalse();
        assertThat(body.invoiceNumber()).matches("\\d{4}-000001");

        Map<String, Object> invoice = jdbc.sql("SELECT net, vat, gross FROM invoice").query().singleRow();
        assertThat((BigDecimal) invoice.get("net")).isEqualByComparingTo("25.00");
        assertThat((BigDecimal) invoice.get("vat")).isEqualByComparingTo("2.35");
        assertThat((BigDecimal) invoice.get("gross")).isEqualByComparingTo("27.35");
        assertThat(countRows("invoice_line")).isEqualTo(2);

        // The outbox row carries the finished message: the poller does not need to read the invoice again.
        Map<String, Object> outbox = jdbc.sql("SELECT status, idempotency_key, payload->>'number' AS payload_number FROM outbox")
                .query().singleRow();
        assertThat(outbox.get("status")).isEqualTo("PENDING");
        assertThat(outbox.get("idempotency_key")).isEqualTo(body.invoiceNumber());
        assertThat(outbox.get("payload_number")).isEqualTo(body.invoiceNumber());
    }

    @Test
    void secondDeliveryOfTheSameOrderGets200AndTheSameInvoiceNumber() {
        String order = TestOrders.json("shop-a", "1001");

        WebhookResponse first = jsonMapper.readValue(postOrder(order).getBody(), WebhookResponse.class);
        ResponseEntity<String> again = postOrder(order);

        assertThat(again.getStatusCode().value()).isEqualTo(200);
        WebhookResponse second = jsonMapper.readValue(again.getBody(), WebhookResponse.class);
        assertThat(second.duplicate()).isTrue();
        assertThat(second.invoiceNumber()).isEqualTo(first.invoiceNumber());
        assertThat(countRows("invoice")).isEqualTo(1);
    }

    @Test
    void sameOrderIdFromAnotherShopIsANewOrder() {
        assertThat(postOrder(TestOrders.json("shop-a", "1001")).getStatusCode().value()).isEqualTo(201);
        assertThat(postOrder(TestOrders.json("shop-b", "1001")).getStatusCode().value()).isEqualTo(201);
        assertThat(countRows("invoice")).isEqualTo(2);
    }

    @Test
    void orderWithoutLinesGets400AndNothingIsStored() {
        String noLines = """
                {"shop": "shop-a", "orderId": "1001", "customer": "Erika Mustermann", "currency": "EUR", "lines": []}
                """;

        ResponseEntity<String> response = postOrder(noLines);

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getBody()).contains("at least one line is required");
        assertThat(countRows("order_inbox")).isZero();
    }

    @Test
    void malformedJsonGets400() {
        ResponseEntity<String> response = postOrder("{\"shop\": ");

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(countRows("order_inbox")).isZero();
    }
}
