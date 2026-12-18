package dev.orderinvoicesync.invoice;

import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL for the webhook transaction. Every method expects to run inside InvoiceService's transaction. */
@Repository
public class InvoiceRepository {

    private final JdbcClient jdbc;

    public InvoiceRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * True if this delivery is the first for the order. If another transaction is inserting the same order
     * right now, PostgreSQL makes this statement wait for it: after its commit we get "conflict, 0 rows".
     */
    public boolean recordInbox(String shop, String orderId, String payload) {
        int rows = jdbc.sql("""
                        INSERT INTO order_inbox (shop, order_id, payload)
                        VALUES (:shop, :orderId, CAST(:payload AS jsonb))
                        ON CONFLICT (shop, order_id) DO NOTHING
                        """)
                .param("shop", shop)
                .param("orderId", orderId)
                .param("payload", payload)
                .update();
        return rows == 1;
    }

    public Optional<String> findNumber(String shop, String orderId) {
        return jdbc.sql("SELECT number FROM invoice WHERE shop = :shop AND order_id = :orderId")
                .param("shop", shop)
                .param("orderId", orderId)
                .query(String.class)
                .optional();
    }

    /**
     * Next number of the year, in three steps inside the invoice transaction.
     * The row stays locked until commit, so two transactions can never get the same number.
     * On rollback the update is undone too: no gaps.
     */
    public int nextNumber(int year) {
        // 1. Make sure the row of the year exists (the first invoice of a year creates it).
        //    Same ON CONFLICT DO NOTHING as the inbox: if the row is already there, nothing happens.
        jdbc.sql("""
                        INSERT INTO invoice_counter (year, last_number) VALUES (:year, 0)
                        ON CONFLICT (year) DO NOTHING
                        """)
                .param("year", year)
                .update();

        // 2. Lock the row: another transaction that wants a number for the same year waits here until we commit.
        int next = jdbc.sql("SELECT last_number FROM invoice_counter WHERE year = :year FOR UPDATE")
                .param("year", year)
                .query(Integer.class)
                .single() + 1;

        // 3. Write the new value. It becomes visible to the others only at commit.
        jdbc.sql("UPDATE invoice_counter SET last_number = :next WHERE year = :year")
                .param("next", next)
                .param("year", year)
                .update();
        return next;
    }

    /** Inserts the invoice and its lines, returns the invoice id. */
    public long insert(InvoiceDocument invoice, int year, int seq) {
        long id = jdbc.sql("""
                        INSERT INTO invoice (number, year, seq, invoice_date, shop, order_id, customer, currency,
                                             net, vat, gross)
                        VALUES (:number, :year, :seq, :invoiceDate, :shop, :orderId, :customer, :currency,
                                :net, :vat, :gross)
                        RETURNING id
                        """)
                .param("number", invoice.number())
                .param("year", year)
                .param("seq", seq)
                .param("invoiceDate", invoice.invoiceDate())
                .param("shop", invoice.shop())
                .param("orderId", invoice.orderId())
                .param("customer", invoice.customer())
                .param("currency", invoice.currency())
                .param("net", invoice.net())
                .param("vat", invoice.vat())
                .param("gross", invoice.gross())
                .query(Long.class)
                .single();

        for (InvoiceDocument.Line line : invoice.lines()) {
            jdbc.sql("""
                            INSERT INTO invoice_line (invoice_id, line_no, description, quantity, unit_net, net, vat_rate)
                            VALUES (:invoiceId, :lineNo, :description, :quantity, :unitNet, :net, :vatRate)
                            """)
                    .param("invoiceId", id)
                    .param("lineNo", line.lineNo())
                    .param("description", line.description())
                    .param("quantity", line.quantity())
                    .param("unitNet", line.unitNet())
                    .param("net", line.net())
                    .param("vatRate", line.vatRate())
                    .update();
        }
        return id;
    }
}
