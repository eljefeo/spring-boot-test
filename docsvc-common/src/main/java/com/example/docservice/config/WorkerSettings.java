package com.example.docservice.config;

import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * Settings shared by every background worker (feedback, long-term storage). Bound under
 * "feedback.worker.*" for callbacks and "long-term-storage.worker.*" for long-term storage.
 */
public record WorkerSettings(
        /** Set false on a server to stop this worker there (the other server keeps going). */
        @DefaultValue("true") boolean enabled,
        /** Scheduled run interval. On-demand triggers run in between. */
        @DefaultValue("5m") Duration pollInterval,
        /** Wait after startup before the first scheduled run. */
        @DefaultValue("30s") Duration initialDelay,
        /** Parallel threads per server. Each holds one DB connection while it works an item. */
        @DefaultValue("4") @Min(1) int threads,
        /** Max items one thread processes per run before yielding. */
        @DefaultValue("100") @Min(1) int maxItemsPerRun,
        /** Attempts before an item is parked as FAILED. */
        @DefaultValue("10") @Min(1) int maxAttempts,
        /** First retry delay; doubles every attempt up to maxBackoff. */
        @DefaultValue("30s") Duration initialBackoff,
        @DefaultValue("1h") Duration maxBackoff,
        /** DB transaction timeout around claim + external call + update. Must exceed the HTTP timeouts. */
        @DefaultValue("60s") Duration transactionTimeout) {

    /** initialBackoff * 2^(attempt-1), capped at maxBackoff, in seconds (min 1). */
    public long backoffSeconds(int attempt) {
        int shift = Math.min(Math.max(attempt - 1, 0), 20);
        long seconds = initialBackoff.toSeconds() * (1L << shift);
        return Math.max(1, Math.min(seconds, maxBackoff.toSeconds()));
    }
}
