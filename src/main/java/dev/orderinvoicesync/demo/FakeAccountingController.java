package dev.orderinvoicesync.demo;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Demo only ("demo" profile): a fake accounting API inside the same app, so the whole flow runs with one command.
 * It shows the receiving side of idempotency: a key seen before gets the first answer again, nothing is booked twice.
 * In the tests WireMock plays this role.
 */
@RestController
@Profile("demo")
public class FakeAccountingController {

    private static final Logger log = LoggerFactory.getLogger(FakeAccountingController.class);

    // Shared on purpose, and safe: a concurrent map, changed only with the atomic putIfAbsent.
    private final Map<String, String> bookings = new ConcurrentHashMap<>();
    private final double failureRate;

    public FakeAccountingController(@Value("${app.fake-datev.failure-rate:0.0}") double failureRate) {
        this.failureRate = failureRate;
    }

    @PostMapping("/fake-datev/invoices")
    public ResponseEntity<Map<String, String>> book(@RequestHeader("Idempotency-Key") String key,
                                                    @RequestBody String invoiceJson) {
        if (ThreadLocalRandom.current().nextDouble() < failureRate) {
            log.info("[fake accounting] {} -> 503 (simulated outage)", key);
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
        String newBooking = "BK-" + UUID.randomUUID().toString().substring(0, 8);
        String earlier = bookings.putIfAbsent(key, newBooking);
        if (earlier != null) {
            log.info("[fake accounting] {} -> 200, already booked as {}", key, earlier);
            return ResponseEntity.ok().header("Idempotent-Replayed", "true").body(Map.of("bookingId", earlier));
        }
        log.info("[fake accounting] {} -> 201, booked as {}", key, newBooking);
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("bookingId", newBooking));
    }
}
