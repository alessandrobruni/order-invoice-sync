package dev.orderinvoicesync.invoice;

import java.time.Clock;
import java.time.LocalDate;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import dev.orderinvoicesync.order.OrderWebhook;
import dev.orderinvoicesync.outbox.OutboxRepository;
import tools.jackson.databind.json.JsonMapper;

/**
 * Turns an order into an invoice, once. Everything happens in one database transaction:
 * inbox row, invoice number, invoice, lines and outbox row are committed together or not at all.
 * No field changes after construction: the singleton is safe to call from many threads.
 */
@Service
public class InvoiceService {

    private static final Logger log = LoggerFactory.getLogger(InvoiceService.class);

    private final InvoiceRepository invoices;
    private final OutboxRepository outbox;
    private final JsonMapper jsonMapper;
    private final Clock clock;

    public InvoiceService(InvoiceRepository invoices, OutboxRepository outbox, JsonMapper jsonMapper, Clock clock) {
        this.invoices = invoices;
        this.outbox = outbox;
        this.jsonMapper = jsonMapper;
        this.clock = clock;
    }

    @Transactional
    public IntakeResult issue(OrderWebhook order, String rawPayload) {
        // Pure work first, so the counter lock below is held as briefly as possible.
        InvoiceDraft draft = InvoiceCalculator.draft(order.lines());
        LocalDate today = LocalDate.now(clock);

        // 1. Duplicate check. The unique key decides, not a "SELECT then INSERT" (two threads could both see nothing).
        if (!invoices.recordInbox(order.shop(), order.orderId(), rawPayload)) {
            String existing = invoices.findNumber(order.shop(), order.orderId())
                    .orElseThrow(() -> new IllegalStateException(
                            "Inbox row without invoice for order " + order.shop() + "/" + order.orderId()));
            log.info("Duplicate webhook for order {}/{}: invoice {} already exists",
                    order.shop(), order.orderId(), existing);
            return new IntakeResult(existing, true);
        }

        // 2. Next number. From here to commit, other new invoices wait for this one: numbers stay in order, no gaps.
        int year = today.getYear();
        int seq = invoices.nextNumber(year);
        String number = InvoiceNumber.format(year, seq);

        // 3. Invoice, lines and outbox row. The accounting API is NOT called here: the poller sends it after commit.
        InvoiceDocument invoice = InvoiceDocument.of(number, today, order, draft);
        long invoiceId = invoices.insert(invoice, year, seq);
        outbox.enqueue(invoiceId, number, jsonMapper.writeValueAsString(invoice));

        log.info("Invoice {} created for order {}/{}: gross {} {}",
                number, order.shop(), order.orderId(), invoice.gross(), invoice.currency());
        return new IntakeResult(number, false);
    }
}
