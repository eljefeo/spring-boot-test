package com.example.docservice.worker;

import java.time.Instant;

/** Snapshot of one worker on THIS server (each server has its own). */
public record WorkerStatus(
        String worker,
        String node,
        boolean enabled,
        boolean running,
        boolean queued,
        String lastTrigger,
        Instant lastRunStarted,
        Instant lastRunFinished,
        int lastRunProcessed,
        long totalProcessed,
        String pollInterval) {
}
