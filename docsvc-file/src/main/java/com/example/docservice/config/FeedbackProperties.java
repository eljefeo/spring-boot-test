package com.example.docservice.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.net.URI;
import java.time.Duration;
import java.util.Map;

/**
 * Feedback service settings (the "your document is ready" callbacks to clients), bound from "feedback.*".
 */
@Validated
@ConfigurationProperties(prefix = "feedback")
public record FeedbackProperties(
        /** Feedback worker schedule/threads/retry. */
        @Valid @DefaultValue WorkerSettings worker,
        @DefaultValue("5s") Duration connectTimeout,
        @DefaultValue("15s") Duration readTimeout,
        /** Optional client certificate for outbound mTLS callbacks. */
        @DefaultValue TlsSettings tls,
        /** Per-client callback configuration, keyed by the client id Apigee puts in the client-id header. */
        @Valid @DefaultValue Map<String, ClientConfig> clients) {

    public record ClientConfig(
            /** The client's endpoint that receives the callback. */
            @NotNull URI callbackUrl,
            /** Optional static headers to send on every callback (e.g. an API key the client issued). */
            @DefaultValue Map<String, String> headers,
            /** Set false to accept documents for a client without calling back. */
            @DefaultValue("true") boolean callbackEnabled) {
    }

    /** Checks a client is configured; used to reject uploads that could never be called back. */
    public boolean isKnownClient(String clientId) {
        return clients != null && clients.containsKey(clientId);
    }
}
