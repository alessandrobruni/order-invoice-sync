package dev.orderinvoicesync.web;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import dev.orderinvoicesync.invoice.IntakeResult;
import dev.orderinvoicesync.invoice.InvoiceService;
import dev.orderinvoicesync.order.InvalidOrderException;
import dev.orderinvoicesync.order.OrderWebhook;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Receives order webhooks. The shop delivers at least once, so the same order can arrive twice,
 * even at the same moment: 201 for a new invoice, 200 for a duplicate (any 2xx stops the shop's retries).
 */
@RestController
public class OrderWebhookController {

    private final JsonMapper jsonMapper;
    private final InvoiceService invoiceService;

    public OrderWebhookController(JsonMapper jsonMapper, InvoiceService invoiceService) {
        this.jsonMapper = jsonMapper;
        this.invoiceService = invoiceService;
    }

    // The body is read as a String: it is stored as received, and a signature check (HMAC) would need the raw bytes.
    @PostMapping(path = "/webhooks/orders", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<WebhookResponse> receive(@RequestBody String body) {
        OrderWebhook order = parse(body);
        IntakeResult result = invoiceService.issue(order, body);
        HttpStatus status = result.duplicate() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(new WebhookResponse(result.invoiceNumber(), result.duplicate()));
    }

    @ExceptionHandler(InvalidOrderException.class)
    public ResponseEntity<ProblemDetail> invalidOrder(InvalidOrderException e) {
        return ResponseEntity.badRequest().body(ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage()));
    }

    private OrderWebhook parse(String body) {
        OrderWebhook order;
        try {
            order = jsonMapper.readValue(body, OrderWebhook.class);
        } catch (JacksonException e) {
            throw new InvalidOrderException("malformed JSON: " + e.getOriginalMessage());
        }
        if (order == null) {
            throw new InvalidOrderException("empty body");
        }
        order.validate();
        return order;
    }

    public record WebhookResponse(String invoiceNumber, boolean duplicate) {
    }
}
