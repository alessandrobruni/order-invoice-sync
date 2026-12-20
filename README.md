# order-invoice-sync

[![build](https://github.com/alessandrobruni/order-invoice-sync/actions/workflows/build.yml/badge.svg)](https://github.com/alessandrobruni/order-invoice-sync/actions/workflows/build.yml)

A small Spring Boot service that turns **online-shop orders into invoices** and sends them to an **accounting API**,
built around the questions that matter when money is involved: the same order arrives twice, two instances create
invoices at the same moment, the accounting system is down.

It is a portfolio project about **concurrency across instances**: unique keys, row locks, `SKIP LOCKED`, a
transactional outbox, retries with idempotency keys. Its sibling,
[spark-parallel-ledger-etl](https://github.com/alessandrobruni/spark-parallel-ledger-etl), is about concurrency
inside one JVM.

The shop and the accounting system are **fake**: a Shopify-like webhook and a DATEV stand-in API (not DATEV's real
format). No real accounts, no keys.

![Flow: a fake shop sends order webhooks at least once; one PostgreSQL transaction writes inbox row, invoice number, invoice and outbox row; an outbox poller claims rows with SKIP LOCKED and sends them in parallel on virtual threads to a fake accounting API, with the invoice number as Idempotency-Key](docs/images/flow.svg)

> **Status: work in progress.** Webhook, invoice numbering, outbox, retries and their tests are in place.
> What comes next is in the [Roadmap](#roadmap).

## The questions, and where the answers are

| Question | Answer in this repo | Test |
|---|---|---|
| The same order arrives twice, even at the same moment: how do you avoid a second invoice? | Primary key on `(shop, order_id)` in `order_inbox` and `INSERT ... ON CONFLICT DO NOTHING`. The database decides, not a "check, then insert" in Java. Duplicates get `200` with the existing number. | `ConcurrentWebhookTest` |
| Two instances create invoices at the same time: how are numbers unique and without gaps? | One counter row per year, incremented inside the invoice transaction. The row stays locked until commit; a rollback undoes the increment. | `ConcurrentWebhookTest` |
| The accounting system is down: how do you retry without booking the invoice twice? | Outbox poller with exponential backoff, `FAILED` after N attempts (dead letter), and the invoice number as `Idempotency-Key` on every attempt. | `OutboxDeliveryTest` |
| Why not call the accounting API inside the database transaction? | The invoice and its outbox row are committed together. The call happens after the commit, in a separate poller, which sends a batch in parallel on virtual threads through an `ExecutorService` (`Executors.newThreadPerTaskExecutor`, one virtual thread per invoice). See [Design notes](#design-notes). | `OrderWebhookControllerTest` |
| Several pollers run at once: who sends what? | `FOR UPDATE SKIP LOCKED` plus a lease; the final update is accepted only from the attempt that still owns the row. | `OutboxDeliveryTest` |

## How it works

A new order, then the same order again. One webhook is one database transaction: the unique key decides about
duplicates, and the counter row of the year stays locked until the commit, so numbers are unique and without gaps:

![Sequence of the webhook: the inbox insert accepts a new order, the counter row of the year is locked with SELECT FOR UPDATE until commit, invoice, lines and outbox row are inserted and committed together, and the shop gets 201 with the number; the same order again finds the inbox key, creates nothing and gets 200 with the same number](docs/images/sequence-webhook.svg)

After the commit, the outbox poller sends the invoice. Two instances claim different rows with
`FOR UPDATE SKIP LOCKED`, every send runs on its own virtual thread, and a retry uses the same `Idempotency-Key`,
so the accounting API books the invoice once:

![Sequence of the outbox: instance A claims two rows with FOR UPDATE SKIP LOCKED and a lease while instance B gets other rows; one invoice is answered 201 and marked SENT, the other times out and is retried after a backoff with the same Idempotency-Key, which the accounting API recognises](docs/images/sequence-outbox.svg)

### Tables

| Table | Main columns | Constraints |
|---|---|---|
| `order_inbox` | shop, order_id, payload (jsonb, as received), received_at | primary key (shop, order_id) |
| `invoice_counter` | year, last_number | primary key (year) |
| `invoice` | number, year, seq, invoice_date, shop, order_id, customer, currency, net, vat, gross | unique (number), unique (year, seq), unique (shop, order_id) |
| `invoice_line` | invoice_id, line_no, description, quantity, unit_net, net, vat_rate | primary key (invoice_id, line_no), foreign key to invoice |
| `outbox` | invoice_id, payload (jsonb), status (PENDING, SENT, FAILED), attempts, next_attempt_at, idempotency_key, last_error | unique (idempotency_key), partial index on due PENDING rows |

The schema is in [`V1__create_tables.sql`](src/main/resources/db/migration/V1__create_tables.sql) (Flyway).

### How `next_attempt_at` moves

One rule: `next_attempt_at` means "do not touch me before this time". `status` says what is left to do
(`PENDING`), the time says when it can be done. Only who moves it forward changes:

- **The claim** moves it 30 s ahead: the lease. "This row is mine; try again only if I disappear."
- **A failure** moves it by the backoff: "try again in 2 s".

Either way, once that time has passed, the row is visible to the claim again. The poller itself runs every
500 ms on every instance: the 30 s are the lease, not the polling interval.

An example with batch size 5 and two pollers, A and B. Each step shows the `outbox` table; the values that
changed are in bold. The same steps with Back and Next buttons:
[`docs/outbox-claim-steps.html`](docs/outbox-claim-steps.html) (download it and open it in a browser).

<details open>
<summary><b>Step 1</b> · now = 10:00:00 · before the claim</summary>

The claim only sees PENDING rows with next_attempt_at <= now: rows 1-6. Row 7 waits for its retry.

| id | invoice_id | status | attempts | next_attempt_at | claim sees it? | note |
|---|---|---|---|---|---|---|
| 1 | 101 | PENDING | 0 | 09:59:50 | due |  |
| 2 | 102 | PENDING | 0 | 09:59:52 | due |  |
| 3 | 103 | PENDING | 0 | 09:59:55 | due |  |
| 4 | 104 | PENDING | 0 | 09:59:57 | due |  |
| 5 | 105 | PENDING | 0 | 09:59:58 | due |  |
| 6 | 106 | PENDING | 0 | 09:59:59 | due |  |
| 7 | 107 | PENDING | 1 | 10:00:20 | hidden | retry after a 503 |

</details>

<details>
<summary><b>Step 2</b> · now = 10:00:00 · poller A claims 5 rows</summary>

The inner SELECT orders the due rows and takes 5 (LIMIT 5, FOR UPDATE SKIP LOCKED). The UPDATE adds 1 to attempts and moves next_attempt_at 30 s ahead. Commit at once: the lock is gone, the future time protects the rows.

| id | invoice_id | status | attempts | next_attempt_at | claim sees it? | note |
|---|---|---|---|---|---|---|
| 1 | 101 | PENDING | **1** | **10:00:30** | hidden | A, lease until 10:00:30 |
| 2 | 102 | PENDING | **1** | **10:00:30** | hidden | A |
| 3 | 103 | PENDING | **1** | **10:00:30** | hidden | A |
| 4 | 104 | PENDING | **1** | **10:00:30** | hidden | A |
| 5 | 105 | PENDING | **1** | **10:00:30** | hidden | A |
| 6 | 106 | PENDING | 0 | 09:59:59 | due | due, but beyond LIMIT 5 |
| 7 | 107 | PENDING | 1 | 10:00:20 | hidden | retry after a 503 |

</details>

<details>
<summary><b>Step 3</b> · now = 10:00:01 · poller B claims, one second later</summary>

Rows 1-5 are in the future, so the WHERE of B does not even see them. B gets row 6.

| id | invoice_id | status | attempts | next_attempt_at | claim sees it? | note |
|---|---|---|---|---|---|---|
| 1 | 101 | PENDING | 1 | 10:00:30 | hidden | A is sending |
| 2 | 102 | PENDING | 1 | 10:00:30 | hidden | A is sending |
| 3 | 103 | PENDING | 1 | 10:00:30 | hidden | A is sending |
| 4 | 104 | PENDING | 1 | 10:00:30 | hidden | A is sending |
| 5 | 105 | PENDING | 1 | 10:00:30 | hidden | A is sending |
| 6 | 106 | PENDING | **1** | **10:00:31** | hidden | B, lease until 10:00:31 |
| 7 | 107 | PENDING | 1 | 10:00:20 | hidden | retry after a 503 |

</details>

<details>
<summary><b>Step 4</b> · now = 10:00:02 · the answers arrive, A freezes on row 5</summary>

201 means SENT, written with WHERE attempts = 1. Instance A freezes while sending row 5, so nothing is written for it.

| id | invoice_id | status | attempts | next_attempt_at | claim sees it? | note |
|---|---|---|---|---|---|---|
| 1 | 101 | **SENT** | 1 | 10:00:30 | sent | 201, by A |
| 2 | 102 | **SENT** | 1 | 10:00:30 | sent | 201, by A |
| 3 | 103 | **SENT** | 1 | 10:00:30 | sent | 201, by A |
| 4 | 104 | **SENT** | 1 | 10:00:30 | sent | 201, by A |
| 5 | 105 | PENDING | 1 | 10:00:30 | hidden | A frozen, no answer |
| 6 | 106 | **SENT** | 1 | 10:00:31 | sent | 201, by B |
| 7 | 107 | PENDING | 1 | 10:00:20 | hidden | retry after a 503 |

</details>

<details>
<summary><b>Step 5</b> · now = 10:00:31 · the lease is over, B takes row 5 again</summary>

Row 5 is in the past again, exactly like row 7: same rule for both. B claims them (ordered by next_attempt_at: 7, then 5) and attempts becomes 2.

| id | invoice_id | status | attempts | next_attempt_at | claim sees it? | note |
|---|---|---|---|---|---|---|
| 1 | 101 | SENT | 1 | 10:00:30 | sent |  |
| 2 | 102 | SENT | 1 | 10:00:30 | sent |  |
| 3 | 103 | SENT | 1 | 10:00:30 | sent |  |
| 4 | 104 | SENT | 1 | 10:00:30 | sent |  |
| 5 | 105 | PENDING | **2** | **10:01:01** | hidden | B takes over |
| 6 | 106 | SENT | 1 | 10:00:31 | sent |  |
| 7 | 107 | PENDING | **2** | **10:01:01** | hidden | B, second try |

</details>

<details>
<summary><b>Step 6</b> · now = 10:00:35 · A wakes up: its update matches 0 rows</summary>

A runs UPDATE ... WHERE id = 5 AND attempts = 1: 0 rows, because attempts is now 2, so its result is thrown away. B sent with the same Idempotency-Key, so the accounting API books the invoice once.

| id | invoice_id | status | attempts | next_attempt_at | claim sees it? | note |
|---|---|---|---|---|---|---|
| 1 | 101 | SENT | 1 | 10:00:30 | sent |  |
| 2 | 102 | SENT | 1 | 10:00:30 | sent |  |
| 3 | 103 | SENT | 1 | 10:00:30 | sent |  |
| 4 | 104 | SENT | 1 | 10:00:30 | sent |  |
| 5 | 105 | **SENT** | 2 | 10:01:01 | sent | A: 0 rows. B: 201 |
| 6 | 106 | SENT | 1 | 10:00:31 | sent |  |
| 7 | 107 | **SENT** | 2 | 10:01:01 | sent | 201, by B |

</details>

## Tests

Integration tests run against a **real PostgreSQL** (Testcontainers) and a **fake accounting API** (WireMock),
over real HTTP. The concurrent tests start all threads together with a latch, so the requests really overlap.

| Test | What it shows |
|---|---|
| Same order from 10 threads at the same moment | One `201`, nine `200`, one invoice, one outbox row |
| 50 different orders from 10 threads | Numbers 1 to 50: no duplicates, no gaps |
| Two pollers in parallel on 40 invoices | 40 rows claimed in total, 40 requests, 40 different keys: each invoice sent once |
| Timeout, then 503, then success | Sent at the third attempt, always with the same `Idempotency-Key` (the first call had been booked on the other side, but the answer came too late) |
| Accounting API always down | `FAILED` after 3 attempts, then left alone |
| 422 from the accounting API | `FAILED` at once: sending the same request again cannot help |
| A poller claims a row and dies | Another poller sends it when the lease ends; the late update of the dead one is rejected |
| Webhook basics | `201` then `200` with the same number, totals and VAT, `400` for invalid orders, same order id in two shops |

Unit tests: `InvoiceCalculatorTest` (VAT rounded once per rate, not per line) and `BackoffTest`.

## Tech stack

| Component | Version |
|---|---|
| Java | 25 (Temurin), virtual threads |
| Spring Boot | 4.1.3: Spring MVC, JDBC (`JdbcClient`), Flyway |
| PostgreSQL | 17, in Docker |
| Tests | JUnit, AssertJ, Testcontainers 2, WireMock 3.13 |
| Build | Maven 3.9.11 via Maven Wrapper |

## Getting started

Prerequisites: **JDK 25** and **Docker Desktop**. Maven is not needed: the wrapper downloads it.

Windows (cmd):

```bat
copy .env.example .env
docker compose up -d
mvnw.cmd verify
mvnw.cmd spring-boot:run -Dspring-boot.run.profiles=demo
```

Git Bash, Linux, macOS:

```bash
cp .env.example .env
docker compose up -d
./mvnw verify
./mvnw spring-boot:run -Dspring-boot.run.profiles=demo
```

`verify` runs all the tests; Testcontainers starts its own PostgreSQL, so the tests do not touch the database of
`docker compose`.

### Demo

With the `demo` profile the app also plays the accounting API, and fails on purpose about one call in three,
so retries show up in the log. In a second window:

```bat
scripts\send-order.cmd          :: 201, invoice created
scripts\send-order.cmd          :: 200, duplicate, same invoice number
scripts\send-duplicates.cmd     :: the same new order 5 times at once: one 201, four 200
scripts\outbox-status.cmd       :: invoices and outbox rows
```

From Git Bash:

```bash
curl -i -X POST http://localhost:8080/webhooks/orders -H "Content-Type: application/json" --data-binary @scripts/order-1001.json
```

In the log, a failed send is followed by a retry with the same key, and the fake API books it once:

```
[fake accounting] 2026-000002 -> 503 (simulated outage)
Invoice 2026-000002 attempt 1 failed, next try in 1000 ms: HTTP 503 from the accounting API
[fake accounting] 2026-000002 -> 201, booked as BK-1a2b3c4d
Invoice 2026-000002 sent (attempt 2)
```

## Configuration

`application.yml`, prefix `app`:

| Property | Default | Meaning |
|---|---|---|
| `invoice.zone` | `Europe/Berlin` | Time zone of the invoice date, and so of the yearly number sequence |
| `outbox.scheduling-enabled` | `true` | Run the poller on a schedule (off in the tests) |
| `outbox.poll-delay-ms` | `500` | Pause between two polls of one instance |
| `outbox.batch-size` | `20` | Rows claimed per poll, sent in parallel |
| `outbox.max-attempts` | `5` | Then the row is `FAILED` |
| `outbox.backoff-base` / `backoff-max` | `1s` / `5m` | Retry delay: 1 s, 2 s, 4 s ... up to the maximum |
| `outbox.lease` | `30s` | How long a claimed row is invisible to other pollers; longer than one send |
| `datev.base-url` | `http://localhost:8089` | Fake accounting API |
| `datev.connect-timeout` / `read-timeout` | `2s` / `5s` | HTTP timeouts |

The database password comes from `.env`, the same file `docker compose` reads.

## Project structure

```
src/main/java/dev/orderinvoicesync/
├── web/          OrderWebhookController     POST /webhooks/orders: 201 new, 200 duplicate, 400 invalid
├── order/        OrderWebhook               the incoming order and its validation
├── invoice/      InvoiceService             the one transaction: inbox, number, invoice, outbox
│                 InvoiceRepository          SQL with JdbcClient
│                 InvoiceCalculator          line amounts, VAT per rate, totals (pure)
├── outbox/       OutboxPoller               claim, send in parallel, record the outcome
│                 OutboxRepository           SKIP LOCKED claim with lease, fenced updates
│                 OutboxScheduler, Backoff
├── accounting/   DatevClient                HTTP client, Idempotency-Key, error classification
└── demo/         FakeAccountingController   "demo" profile only
src/main/resources/db/migration/            Flyway
src/test/java/dev/orderinvoicesync/         IntegrationTest (PostgreSQL + WireMock) and the tests above
scripts/                                    demo commands for Windows cmd
```

## Design notes

> In short: the webhook and the export are **at-least-once**; idempotency makes them **effectively exactly-once**.
> The external system is **never called inside the transaction**. With several instances, **the database decides**:
> a unique key for duplicates, a row lock for the invoice number, `SKIP LOCKED` for the outbox.
> `synchronized` would only work inside one JVM.

- **Duplicates are stopped by a unique key, not by a check.** "SELECT, and INSERT if missing" fails under
  concurrency: two requests both see nothing and both insert. With `INSERT ... ON CONFLICT DO NOTHING` the second
  request waits for the first transaction on the unique index, then gets "0 rows" and returns the existing number.
  `invoice` has its own unique key on the order as a second safety net.
- **A duplicate gets `200`, not `409`.** Shops retry webhooks until they get a 2xx; an error code for "already done"
  would only produce more retries.
- **Invoice numbers from a counter row, not from a sequence.** Accounting rules usually want invoice numbers that
  are unique and sequential, and every gap has to be explained. A PostgreSQL sequence is faster but is not rolled
  back, so a failed transaction leaves a hole. The counter row is updated in the invoice transaction, in three
  steps: make sure the row of the year exists (`INSERT ... ON CONFLICT DO NOTHING`), lock it with
  `SELECT ... FOR UPDATE`, then `UPDATE` it. A rollback undoes the update too.
  The price: new invoices of the same year are numbered one after another. To keep that queue short, everything
  that can be done before (validation, totals) happens before the increment, and nothing slow happens after it.
- **One sequence for all shops, to keep the example small.** The counter row is per year and shared by every
  shop, because this repo is about inbox, outbox and concurrency. In a real multi-shop system each seller issues
  its own invoices and needs its own gapless sequence, so the counter key would be `(shop, year)` and the invoice
  number unique per shop. That also makes the lock per shop: different shops never wait for each other.
- **Transactional outbox instead of calling the API in the transaction.** Calling it inside would keep a
  database connection and a row lock busy for the whole HTTP call, and a slow API would stop invoicing. Worse,
  the two systems could disagree: the call succeeds and then the commit fails (the invoice exists there, not
  here), or the commit succeeds and the call fails (nobody retries). Here the invoice and its outbox row are
  committed together; a poller sends after the commit and retries until it gets an answer.
- **The outbox row carries the message.** The JSON sent to the accounting API is built in the invoice transaction
  and stored in the row, so the poller only sends payloads and knows nothing about invoices. A retry sends exactly
  what was decided at commit time.
- **Claim with a lease, send outside any transaction.** The poller claims rows in one short statement
  (`FOR UPDATE SKIP LOCKED`, `next_attempt_at` moved forward by the lease) and commits at once. Row locks are
  never held during HTTP. If the instance dies while sending, the lease ends and another poller picks the row up.
- **`attempts` as a fencing token.** Every claim increments `attempts`, and the final update only applies
  `WHERE attempts = <value at claim>`. A poller that comes back after its lease ended cannot overwrite the work of
  the poller that took over.
- **The invoice number is the idempotency key.** A random UUID per attempt would defeat the purpose. A stable
  business key lets the other side recognise a retry, including the dangerous case where our call timed out
  after the invoice had been booked.
- **Which errors are retried.** Timeouts, connection errors, 5xx, 408 and 429: the next attempt may work.
  Other 4xx mean the request itself is wrong, so the row goes straight to `FAILED` for a person to look at.
- **One clock: the database's.** `next_attempt_at` and the lease are computed with `now()` in SQL, so instances
  with slightly different clocks still agree on what is due.
- **Virtual threads where the time goes into waiting.** Tomcat requests and the sends of one batch run on virtual
  threads. They do not make the connection pool bigger: the Hikari pool (10) is the real limit on parallel
  database work, and the batch size is the limit on parallel calls to the accounting API.
- **Stateless singletons.** Services, repositories and the poller have no mutable fields: one instance is shared by
  all request threads. The only shared state is in the demo's fake API, a `ConcurrentHashMap` changed only
  with `putIfAbsent`.
- **VAT per rate, rounded once.** Rounding each line and adding the results can be off by a few cents;
  `InvoiceCalculatorTest` has an example. Unit prices with more than two decimals are rejected.
- **The raw webhook body is stored.** It is kept as received in `order_inbox.payload`, and it is what a signature
  check (HMAC over the raw bytes) needs.

## Roadmap

- [x] Project skeleton: Maven Wrapper, Spring Boot 4.1, PostgreSQL in Docker, Flyway
- [x] Webhook: idempotent intake, gapless yearly invoice numbers, outbox row in the same transaction
- [x] Outbox poller: `SKIP LOCKED` with lease, parallel sends on virtual threads, backoff, dead letter
- [x] Integration tests with Testcontainers and WireMock, one per question above
- [x] Demo profile with an in-app fake accounting API
- [ ] Two instances of the app with Docker Compose: the same tests with two real JVMs
- [ ] One invoice sequence per shop: counter keyed by `(shop, year)`
- [ ] HMAC signature check on the webhook
- [ ] Jitter in the backoff, so many failed rows do not retry at the same instant
- [ ] Metrics: outbox lag, `FAILED` count (Micrometer, OpenTelemetry)
- [ ] GCP: Cloud Run and Cloud SQL; Pub/Sub as an alternative to polling
- [ ] Retention: clean up old `SENT` rows and inbox payloads

## License

[MIT](LICENSE). This is a personal project, written from scratch on personal time and hardware, with a fake shop
and a fake accounting API.
