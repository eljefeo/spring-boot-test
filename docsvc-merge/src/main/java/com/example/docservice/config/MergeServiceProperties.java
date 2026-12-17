package com.example.docservice.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;

/** "merge.*" settings. */
@Validated
@ConfigurationProperties(prefix = "merge")
public record MergeServiceProperties(
        /** Upper bound on document ids per merge request. */
        @DefaultValue("500") @Min(1) int maxDocuments,
        /** Reject the merge if the combined input exceeds this many bytes (protects disk/heap/network). */
        @DefaultValue("2147483648") @Min(1) long maxTotalBytes,
        /** Local scratch space for downloaded sources and the merged output (default: java.io.tmpdir). */
        Path tempPath,
        /** Apigee URL of the merge proxy; used for the status URL in Location headers. */
        @NotNull URI publicBaseUrl,
        /**
         * How long a claimed (PROCESSING) merge belongs to one worker. If the server dies, another
         * worker takes the row over after this. Must comfortably exceed the longest merge
         * (lookup + all downloads + merge + upload).
         */
        @DefaultValue("30m") Duration lease,
        /** Merge worker schedule/threads/retry. */
        @Valid @DefaultValue WorkerSettings worker,
        @Valid @NotNull FileApi fileApi,
        @Valid @NotNull OAuth oauth) {

    public Path effectiveTempPath() {
        return tempPath != null ? tempPath : Path.of(System.getProperty("java.io.tmpdir"));
    }

    /** How merge reaches the file service: through its Apigee proxy. */
    public record FileApi(
            /** Apigee URL of the file service proxy, e.g. https://api.example.com/file-service */
            @NotNull URI baseUrl,
            @DefaultValue("10s") Duration connectTimeout,
            /** Covers downloading/uploading whole PDFs. */
            @DefaultValue("120s") Duration readTimeout,
            /** Upload attempts on 5xx/network errors (safe: every attempt carries the same Idempotency-Key). */
            @DefaultValue("3") @Min(1) int uploadAttempts,
            /** Optional client certificate if Apigee requires mTLS from internal callers. */
            @DefaultValue TlsSettings tls) {
    }

    /** OAuth 2.0 client-credentials grant against Apigee for merge's own identity. */
    public record OAuth(
            @NotNull URI tokenUrl,
            /** The merge service's Apigee app id; must be in the file service's docservice.security.trusted-service-client-ids. */
            @NotBlank String clientId,
            /** Supplied on the server via DOCSVC_MERGE_CLIENT_SECRET, never committed. */
            @NotBlank String clientSecret,
            /** Optional space-separated scopes. */
            String scope,
            /** Refresh the token this long before it expires. */
            @DefaultValue("60s") Duration refreshBeforeExpiry) {
    }
}
