package dev.orderinvoicesync;

/** Webhook bodies for the tests. Two lines with the two German VAT rates. */
public final class TestOrders {

    private TestOrders() {
    }

    /** Coffee beans 2 x 10.00 at 7% and a mug 1 x 5.00 at 19%: net 25.00, VAT 1.40 + 0.95 = 2.35, gross 27.35. */
    public static String json(String shop, String orderId) {
        return """
                {
                  "shop": "%s",
                  "orderId": "%s",
                  "customer": "Erika Mustermann",
                  "currency": "EUR",
                  "lines": [
                    {"description": "Coffee beans 1 kg", "quantity": 2, "unitNet": 10.00, "vatRate": 7},
                    {"description": "Coffee mug", "quantity": 1, "unitNet": 5.00, "vatRate": 19}
                  ]
                }
                """.formatted(shop, orderId);
    }
}
