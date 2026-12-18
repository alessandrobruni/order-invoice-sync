-- Every accepted webhook. The primary key makes a second delivery of the same order a no-op
-- (INSERT ... ON CONFLICT DO NOTHING). The raw payload is kept as received.
CREATE TABLE order_inbox (
    shop        text        NOT NULL,
    order_id    text        NOT NULL,
    payload     jsonb       NOT NULL,
    received_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT order_inbox_pk PRIMARY KEY (shop, order_id)
);

-- One row per year. Incrementing it locks the row until commit: numbers are unique and without gaps.
CREATE TABLE invoice_counter (
    year        integer PRIMARY KEY,
    last_number integer NOT NULL
);

CREATE TABLE invoice (
    id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    number       text          NOT NULL,
    year         integer       NOT NULL,
    seq          integer       NOT NULL,
    invoice_date date          NOT NULL,
    shop         text          NOT NULL,
    order_id     text          NOT NULL,
    customer     text          NOT NULL,
    currency     char(3)       NOT NULL,
    net          numeric(12,2) NOT NULL,
    vat          numeric(12,2) NOT NULL,
    gross        numeric(12,2) NOT NULL,
    created_at   timestamptz   NOT NULL DEFAULT now(),
    CONSTRAINT invoice_number_uq   UNIQUE (number),
    CONSTRAINT invoice_year_seq_uq UNIQUE (year, seq),
    -- Second safety net behind order_inbox: one invoice per order, whatever the code does.
    CONSTRAINT invoice_order_uq    UNIQUE (shop, order_id)
);

CREATE TABLE invoice_line (
    invoice_id  bigint        NOT NULL REFERENCES invoice (id),
    line_no     integer       NOT NULL,
    description text          NOT NULL,
    quantity    integer       NOT NULL,
    unit_net    numeric(12,2) NOT NULL,
    net         numeric(12,2) NOT NULL,
    vat_rate    numeric(5,2)  NOT NULL,
    CONSTRAINT invoice_line_pk PRIMARY KEY (invoice_id, line_no)
);

-- Invoices waiting to be sent to the accounting API. Written in the same transaction as the invoice,
-- with the message already built: the poller sends the payload as it is and knows nothing about invoices.
CREATE TABLE outbox (
    id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    invoice_id      bigint      NOT NULL REFERENCES invoice (id),
    payload         jsonb       NOT NULL,
    status          text        NOT NULL DEFAULT 'PENDING',
    attempts        integer     NOT NULL DEFAULT 0,
    next_attempt_at timestamptz NOT NULL DEFAULT now(),
    idempotency_key text        NOT NULL,
    last_error      text,
    sent_at         timestamptz,
    created_at      timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT outbox_status_ck CHECK (status IN ('PENDING', 'SENT', 'FAILED')),
    CONSTRAINT outbox_idempotency_key_uq UNIQUE (idempotency_key)
);

-- The poller only reads PENDING rows that are due: a small partial index.
CREATE INDEX outbox_due_idx ON outbox (next_attempt_at, id) WHERE status = 'PENDING';
