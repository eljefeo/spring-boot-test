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
 * Long-term storage settings, bound from "long-term-storage.*".
 */
@Validated
@ConfigurationProperties(prefix = "long-term-storage")
public record LongTermStorageProperties(
        /** External archive system endpoint that receives the document. */
        @NotNull URI endpointUrl,
        /** Static headers for the archive call (API key, system id, ...). */
        @DefaultValue Map<String, String> headers,
        /** JSON field in the archive system's response holding its archive/reference id (optional). */
        @DefaultValue("archiveId") String responseIdField,
        @DefaultValue("10s") Duration connectTimeout,
        /** Archiving uploads the whole PDF, so allow longer than a callback. */
        @DefaultValue("120s") Duration readTimeout,
        @DefaultValue TlsSettings tls,
        /** Long-term storage worker schedule/threads/retry. */
        @Valid @DefaultValue WorkerSettings worker) {
}
