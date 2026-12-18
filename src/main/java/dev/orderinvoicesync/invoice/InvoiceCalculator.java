package dev.orderinvoicesync.invoice;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import dev.orderinvoicesync.order.OrderWebhook;

/** Line amounts and totals. Pure functions: no database, no clock. */
public final class InvoiceCalculator {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private InvoiceCalculator() {
    }

    /**
     * VAT is computed once per rate, on the sum of the lines with that rate, and rounded once.
     * Rounding every line and adding the results can be off by a few cents.
     */
    public static InvoiceDraft draft(List<OrderWebhook.Line> orderLines) {
        List<InvoiceDocument.Line> lines = new ArrayList<>();
        // TreeMap compares with compareTo: 19 and 19.00 are the same rate.
        Map<BigDecimal, BigDecimal> netByRate = new TreeMap<>();
        int lineNo = 0;
        for (OrderWebhook.Line line : orderLines) {
            // Exact: unit prices have at most 2 decimals (checked when the order is validated).
            BigDecimal unitNet = line.unitNet().setScale(2);
            BigDecimal net = unitNet.multiply(BigDecimal.valueOf(line.quantity()));
            lines.add(new InvoiceDocument.Line(++lineNo, line.description(), line.quantity(), unitNet, net, line.vatRate()));
            netByRate.merge(line.vatRate(), net, BigDecimal::add);
        }

        BigDecimal net = BigDecimal.ZERO.setScale(2);
        BigDecimal vat = BigDecimal.ZERO.setScale(2);
        for (Map.Entry<BigDecimal, BigDecimal> rate : netByRate.entrySet()) {
            net = net.add(rate.getValue());
            vat = vat.add(rate.getValue().multiply(rate.getKey()).divide(HUNDRED, 2, RoundingMode.HALF_UP));
        }
        return new InvoiceDraft(List.copyOf(lines), net, vat, net.add(vat));
    }
}
