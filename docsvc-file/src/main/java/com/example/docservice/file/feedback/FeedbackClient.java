package com.example.docservice.file.feedback;

import com.example.docservice.common.OutboundHttp;
import com.example.docservice.common.logging.RequestLoggingFilter;
import com.example.docservice.config.FeedbackProperties;
import com.example.docservice.config.FeedbackProperties.ClientConfig;
import com.example.docservice.file.service.FileService;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.net.URI;

/**
 * Sends the "your document is ready" callback to the client's configured URL.
 *
 * Delivery is at-least-once (a server can crash after the client got the call but before COMPLETE
 * is committed), so every call carries an Idempotency-Key = event id that clients should de-dupe on.
 * Any non-2xx response or I/O error throws, and the worker schedules a retry.
 */
@Component
public class FeedbackClient {

    public record FeedbackPayload(
            long eventId,
            String eventType,
            String documentId,
            String fileName,
            long fileSize,
            String sha256,
            String externalRef,
            URI documentUrl,
            URI contentUrl) {
    }

    private final FileService fileService;
    private final RestClient restClient;

    public FeedbackClient(FeedbackProperties props, FileService fileService, RestClient.Builder builder) {
        this.fileService = fileService;
        this.restClient = builder
                .requestFactory(OutboundHttp.requestFactory(props.connectTimeout(),
                        props.readTimeout(), props.tls()))
                .build();
    }

    /** @throws RuntimeException on any failure; the caller decides retry vs. FAILED. */
    public void send(ClaimedEvent event, ClientConfig client) {
        FeedbackPayload payload = new FeedbackPayload(
                event.eventId(), event.eventType(), event.documentId(), event.fileName(), event.fileSize(),
                event.sha256(), event.externalRef(),
                fileService.publicDocumentUri(event.documentId()), fileService.publicContentUri(event.documentId()));

        restClient.post()
                .uri(client.callbackUrl())
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", String.valueOf(event.eventId()))
                .headers(h -> {
                    if (event.correlationId() != null) {
                        h.set(RequestLoggingFilter.CORRELATION_HEADER, event.correlationId());
                    }
                    if (client.headers() != null) {
                        client.headers().forEach(h::set);
                    }
                })
                .body(payload)
                .retrieve()          // 4xx/5xx -> RestClientResponseException
                .toBodilessEntity();
    }
}
