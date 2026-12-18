@echo off
rem Sends one order webhook to the running app.
rem Usage: scripts\send-order.cmd [json file]      default: scripts\order-1001.json
rem Run it twice: the first answer is 201 (new invoice), the second 200 (duplicate, same invoice number).
setlocal
set "FILE=%~1"
if "%FILE%"=="" set "FILE=%~dp0order-1001.json"
curl -s -w "\nHTTP %%{http_code}\n" -X POST http://localhost:8080/webhooks/orders -H "Content-Type: application/json" --data-binary "@%FILE%"
