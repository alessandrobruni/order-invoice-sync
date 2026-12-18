package dev.orderinvoicesync;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;

/**
 * Real PostgreSQL (Testcontainers) and a fake accounting API (WireMock), started once for all test classes.
 * Every test class extends this one with the same settings, so Spring builds the context only once.
 * The scheduler is off: tests call OutboxPoller.pollOnce() themselves, so nothing runs behind their back.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "app.outbox.scheduling-enabled=false",
                "app.outbox.batch-size=5",
                "app.outbox.max-attempts=3",
                // No waiting between retries in tests; the delays themselves are covered by BackoffTest.
                "app.outbox.backoff-base=0s",
                // Long enough for a cold WireMock on a laptop, short enough for the timeout test.
                "app.datev.read-timeout=1s"
        })
public abstract class IntegrationTest {

    // Same image as docker-compose.yml.
    protected static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));
    protected static final WireMockServer ACCOUNTING_API = new WireMockServer(WireMockConfiguration.options().dynamicPort());

    static {
        // Stopped at the end by Testcontainers' cleanup container (Ryuk) and by the JVM exit.
        POSTGRES.start();
        ACCOUNTING_API.start();
    }

    @DynamicPropertySource
    static void connections(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("app.datev.base-url", ACCOUNTING_API::baseUrl);
    }

    @Autowired
    protected JdbcClient jdbc;

    @Value("${local.server.port}")
    private int port;

    @BeforeEach
    void cleanState() {
        jdbc.sql("TRUNCATE outbox, invoice_line, invoice, invoice_counter, order_inbox RESTART IDENTITY CASCADE")
                .update();
        ACCOUNTING_API.resetAll();
    }

    /** Posts a webhook over real HTTP and returns the response, also for 4xx (no exception). */
    protected ResponseEntity<String> postOrder(String json) {
        return RestClient.create("http://localhost:" + port)
                .post()
                .uri("/webhooks/orders")
                .contentType(MediaType.APPLICATION_JSON)
                .body(json)
                .retrieve()
                .onStatus(HttpStatusCode::isError, (request, response) -> { })
                .toEntity(String.class);
    }

    protected int countRows(String table) {
        return jdbc.sql("SELECT count(*) FROM " + table).query(Integer.class).single();
    }

    /**
     * Runs the task on n platform threads that all start together (start latch), and returns the results in order.
     * Without the latch the first thread would often finish before the last one starts: no real race.
     */
    protected static <T> List<T> runConcurrently(int threads, IntFunction<T> task) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                int index = i;
                futures.add(pool.submit(() -> {
                    start.await();
                    return task.apply(index);
                }));
            }
            start.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get(60, TimeUnit.SECONDS));
            }
            return results;
        }
    }
}
