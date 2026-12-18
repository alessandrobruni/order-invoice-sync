package dev.orderinvoicesync.accounting;

import java.net.http.HttpClient;

import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * HTTP client for the fake accounting API. The invoice number is the Idempotency-Key:
 * if a send times out after the other side has booked the invoice, the retry carries the same key
 * and the other side answers "already booked" instead of booking it twice.
 */
@Component
public class DatevClient implements AccountingClient {

    private final RestClient restClient;

    public DatevClient(DatevProperties properties) {
        // Built here rather than from Boot's RestClient.Builder: only the timeouts and the base URL matter.
        HttpClient httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(properties.connectTimeout())
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(properties.readTimeout());
        this.restClient = RestClient.builder()
                .baseUrl(properties.baseUrl())
                .requestFactory(requestFactory)
                .build();
    }

    @Override
    public void send(String idempotencyKey, String invoiceJson) {
        try {
            restClient.post()
                    .uri("/invoices")
                    .header("Idempotency-Key", idempotencyKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(invoiceJson)
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientResponseException e) {
            // The server answered, with an error status: we decide from the status.
            // 5xx, 408, 429: a temporary problem on their side, try again later. Other 4xx: our request is wrong, FAILED.
            int status = e.getStatusCode().value();
            boolean retryable = status >= 500 || status == 408 || status == 429;
            throw new DeliveryFailedException("HTTP " + status + " from the accounting API", retryable, e);
        } catch (ResourceAccessException e) {
            // The server did not answer: timeout, connection refused, connection dropped...
            // We do not know if the invoice arrived, so we send it again, with the same Idempotency-Key:
            // if it had arrived, the accounting API recognises the key and does not book it twice.
            throw new DeliveryFailedException("No answer from the accounting API: " + e.getMessage(), true, e);
        }
    }
}
