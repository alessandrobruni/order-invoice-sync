package dev.orderinvoicesync.invoice;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.orderinvoicesync.order.OrderWebhook;

import static org.assertj.core.api.Assertions.assertThat;

class InvoiceCalculatorTest {

    @Test
    void totalsWithTwoVatRates() {
        InvoiceDraft draft = InvoiceCalculator.draft(List.of(
                line("Coffee beans 1 kg", 2, "10.00", "7"),
                line("Coffee mug", 1, "5.00", "19")));

        assertThat(draft.lines()).extracting(InvoiceDocument.Line::net)
                .containsExactly(new BigDecimal("20.00"), new BigDecimal("5.00"));
        assertThat(draft.net()).isEqualByComparingTo("25.00");
        assertThat(draft.vat()).isEqualByComparingTo("2.35"); // 1.40 + 0.95
        assertThat(draft.gross()).isEqualByComparingTo("27.35");
    }

    @Test
    void vatIsRoundedOncePerRateNotOncePerLine() {
        // Per line: 0.13 x 19% = 0.0247 -> 0.02, three times = 0.06.
        // Per rate: 0.39 x 19% = 0.0741 -> 0.07. The second is what the customer's total should show.
        InvoiceDraft draft = InvoiceCalculator.draft(List.of(
                line("Sticker A", 1, "0.13", "19"),
                line("Sticker B", 1, "0.13", "19"),
                line("Sticker C", 1, "0.13", "19.00")));

        assertThat(draft.vat()).isEqualByComparingTo("0.07");
        assertThat(draft.gross()).isEqualByComparingTo("0.46");
    }

    @Test
    void zeroRatedLinesAddNoVat() {
        InvoiceDraft draft = InvoiceCalculator.draft(List.of(line("Gift card", 1, "50.00", "0")));

        assertThat(draft.vat()).isEqualByComparingTo("0.00");
        assertThat(draft.gross()).isEqualByComparingTo("50.00");
    }

    private static OrderWebhook.Line line(String description, int quantity, String unitNet, String vatRate) {
        return new OrderWebhook.Line(description, quantity, new BigDecimal(unitNet), new BigDecimal(vatRate));
    }
}
