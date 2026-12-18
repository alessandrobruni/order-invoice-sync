package dev.orderinvoicesync.invoice;

/** Invoice numbers look like 2026-000042: year, then the position in that year's sequence. */
public final class InvoiceNumber {

    private InvoiceNumber() {
    }

    public static String format(int year, int seq) {
        return "%d-%06d".formatted(year, seq);
    }
}
