package dev.orderinvoicesync.order;

import java.math.BigDecimal;
import java.util.List;

/**
 * The order as the fake shop sends it. Shopify-like, not Shopify's real format.
 * Amounts are net; vatRate is a percentage (19 means 19%).
 */
public record OrderWebhook(String shop, String orderId, String customer, String currency, List<Line> lines) {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    public record Line(String description, int quantity, BigDecimal unitNet, BigDecimal vatRate) {
    }

    /** Throws InvalidOrderException with the first problem found. */
    public void validate() {
        require(notBlank(shop), "shop is required");
        require(notBlank(orderId), "orderId is required");
        require(notBlank(customer), "customer is required");
        require(currency != null && currency.matches("[A-Z]{3}"), "currency must be a 3-letter ISO code");
        require(lines != null && !lines.isEmpty(), "at least one line is required");
        for (int i = 0; i < lines.size(); i++) {
            Line line = lines.get(i);
            String at = "line " + (i + 1) + ": ";
            require(line != null, at + "is empty");
            require(notBlank(line.description()), at + "description is required");
            require(line.quantity() > 0, at + "quantity must be positive");
            require(line.unitNet() != null && line.unitNet().signum() >= 0, at + "unitNet must be zero or more");
            // Cents only: line amounts are then exact, no rounding before VAT.
            require(line.unitNet().scale() <= 2, at + "unitNet must have at most 2 decimals");
            require(line.vatRate() != null && line.vatRate().signum() >= 0 && line.vatRate().compareTo(HUNDRED) <= 0,
                    at + "vatRate must be between 0 and 100");
            require(line.vatRate().scale() <= 2, at + "vatRate must have at most 2 decimals");
        }
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new InvalidOrderException(message);
        }
    }
}
