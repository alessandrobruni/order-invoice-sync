package dev.orderinvoicesync.invoice;

import java.math.BigDecimal;
import java.util.List;

/** Lines and totals of an invoice that has no number yet. */
public record InvoiceDraft(List<InvoiceDocument.Line> lines, BigDecimal net, BigDecimal vat, BigDecimal gross) {
}
