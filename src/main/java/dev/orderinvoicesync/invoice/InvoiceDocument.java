package dev.orderinvoicesync.invoice;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import dev.orderinvoicesync.order.OrderWebhook;

/** The invoice as stored, and as sent to the accounting API (serialized to JSON in the outbox row). */
public record InvoiceDocument(String number, LocalDate invoiceDate, String shop, String orderId, String customer,
                              String currency, BigDecimal net, BigDecimal vat, BigDecimal gross, List<Line> lines) {

    public record Line(int lineNo, String description, int quantity, BigDecimal unitNet, BigDecimal net,
                       BigDecimal vatRate) {
    }

    static InvoiceDocument of(String number, LocalDate invoiceDate, OrderWebhook order, InvoiceDraft draft) {
        return new InvoiceDocument(number, invoiceDate, order.shop(), order.orderId(), order.customer(),
                order.currency(), draft.net(), draft.vat(), draft.gross(), draft.lines());
    }
}
