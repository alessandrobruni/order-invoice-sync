@echo off
rem Shows the invoices and the outbox rows, read from the PostgreSQL container.
docker exec order-invoice-postgres psql -U orders_app -d orders ^
  -c "SELECT number, shop, order_id, net, vat, gross FROM invoice ORDER BY seq" ^
  -c "SELECT idempotency_key, status, attempts, next_attempt_at, last_error FROM outbox ORDER BY id"
