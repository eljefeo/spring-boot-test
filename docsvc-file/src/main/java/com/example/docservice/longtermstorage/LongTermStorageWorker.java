package com.example.docservice.longtermstorage;

import com.example.docservice.common.logging.Actions;
import com.example.docservice.common.logging.LogContext;
import com.example.docservice.common.logging.LogFields;
import com.example.docservice.config.LongTermStorageProperties;
import com.example.docservice.file.service.DocumentStorageService;
import com.example.docservice.worker.PollingWorker;
import com.example.docservice.worker.WorkerType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.client.RestClientResponseException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Long-term storage worker: sends PENDING long-term storage rows' documents to the external archive system.
 * Runs every long-term-storage.worker.poll-interval (5 min) and immediately after a new request commits.
 * Same two-server locking as the feedback worker:
 *
 *   BEGIN
 *     SELECT ... FROM long_term_storage WHERE status='PENDING' ... FOR UPDATE SKIP LOCKED  -> lock ONE row
 *     upload the PDF to the archive system
 *     UPDATE status='COMPLETED', storage_reference=...   (or retry / FAILED)
 *   COMMIT
 *
 * The upload happens while the row lock is held, so long-term-storage.worker.transaction-timeout must exceed
 * long-term-storage.read-timeout.
 */
@Component
public class LongTermStorageWorker extends PollingWorker {

    private final LongTermStorageQueueRepository queue;
    private final LongTermStorageGateway gateway;
    private final DocumentStorageService storage;

    public LongTermStorageWorker(LongTermStorageQueueRepository queue, LongTermStorageGateway gateway, DocumentStorageService storage,
                          LongTermStorageProperties props, PlatformTransactionManager txManager) {
        super(WorkerType.LONG_TERM_STORAGE, props.worker(), txManager);
        this.queue = queue;
        this.gateway = gateway;
        this.storage = storage;
    }

    @Scheduled(fixedDelayString = "${long-term-storage.worker.poll-interval:5m}",
               initialDelayString = "${long-term-storage.worker.initial-delay:45s}")
    public void scheduledRun() {
        requestRun("schedule");
    }

    @Override
    protected boolean processOne() {
        Optional<ClaimedLongTermStorage> claimed = queue.claimNext();
        if (claimed.isEmpty()) {
            return false;
        }
        ClaimedLongTermStorage a = claimed.get();
        int attempt = a.attempts() + 1;

        try (LogContext ignored = LogContext.of(
                LogFields.CORRELATION_ID, a.correlationId(),
                LogFields.LONG_TERM_STORAGE_ID, a.longTermStorageId(),
                LogFields.DOCUMENT_ID, a.documentId(),
                LogFields.CLIENT_ID, a.clientId(),
                LogFields.ATTEMPT, attempt)) {

            long start = System.nanoTime();
            try {
                Path file = storage.resolve(a.filePath());
                if (!Files.isReadable(file)) {
                    throw new IllegalStateException("Document file missing from NAS: " + a.filePath());
                }
                String reference = gateway.archive(a, file);
                queue.markCompleted(a.longTermStorageId(), node, reference);
                Actions.info(log, Actions.LONG_TERM_STORAGE_SEND, "success", "Document archived",
                        "storageReference", reference, "sizeBytes", a.fileSize(), LogFields.DURATION_MS, ms(start));
            } catch (Exception e) {
                handleFailure(a, attempt, e, ms(start));
            }
            return true;
        }
    }

    private void handleFailure(ClaimedLongTermStorage a, int attempt, Exception e, long durationMs) {
        String error = e instanceof RestClientResponseException r
                ? "HTTP " + r.getStatusCode().value() + " " + r.getStatusText()
                : e.getClass().getSimpleName() + ": " + e.getMessage();
        if (attempt >= settings().maxAttempts()) {
            queue.markFailed(a.longTermStorageId(), node, error);
            Actions.error(log, Actions.LONG_TERM_STORAGE_SEND, "failed", "Long-term storage FAILED permanently; needs manual re-drive",
                    null, "error", error, LogFields.DURATION_MS, durationMs);
        } else {
            long delay = settings().backoffSeconds(attempt);
            queue.scheduleRetry(a.longTermStorageId(), node, error, delay);
            Actions.warn(log, Actions.LONG_TERM_STORAGE_SEND, "retry", "Long-term storage failed; retry scheduled",
                    "error", error, "retryInSeconds", delay, LogFields.DURATION_MS, durationMs);
        }
    }

    private static long ms(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}
