@echo off
rem Sends the same order 5 times at the same moment, like a shop that delivers a webhook more than once.
rem Expected: one HTTP 201 and four HTTP 200, and a single invoice (check with scripts\outbox-status.cmd).
setlocal
set "FILE=%~dp0order-1002.json"
for /l %%i in (1,1,5) do start "" /b curl -s -o NUL -w "request %%i: HTTP %%{http_code}\n" -X POST http://localhost:8080/webhooks/orders -H "Content-Type: application/json" --data-binary "@%FILE%"
