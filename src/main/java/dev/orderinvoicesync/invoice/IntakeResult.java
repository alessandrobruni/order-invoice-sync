package dev.orderinvoicesync.invoice;

/** Outcome of one webhook delivery: the invoice number, and whether the order had already been invoiced. */
public record IntakeResult(String invoiceNumber, boolean duplicate) {
}
