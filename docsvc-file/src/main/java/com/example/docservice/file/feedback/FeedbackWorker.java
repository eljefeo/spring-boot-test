package com.example.docservice.file.feedback;

import com.example.docservice.common.logging.Actions;
import com.example.docservice.common.logging.LogContext;
import com.example.docservice.common.logging.LogFields;
import com.example.docservice.config.FeedbackProperties;
import com.example.docservice.config.FeedbackProperties.ClientConfig;
import com.example.docservice.worker.PollingWorker;
import com.example.docservice.worker.WorkerType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.client.RestClientResponseException;

import java.util.Optional;

/**
 * Feedback worker: tells clients their document is stored. Runs every feedback.worker.poll-interval
 * (5 min) and immediately after every new DOCUMENT_STORED event commits. Runs on BOTH servers:
 *
 *   BEGIN
 *     SELECT ... FROM document_events WHERE status='PENDING' ... FOR UPDATE SKIP LOCKED  -> lock ONE row
 *     POST callback to the client
 *     UPDATE status='COMPLETE'   (or schedule a retry / mark FAILED)
 *   COMMIT
 *
 * While server A holds event 17's lock, server B's identical SELECT skips 17 and locks 18.
 */
@Component
public class FeedbackWorker extends PollingWorker {

    private final FeedbackEventRepository eventRepo;
    private final FeedbackClient feedbackClient;
    private final FeedbackProperties props;

    public FeedbackWorker(FeedbackEventRepository eventRepo, FeedbackClient feedbackClient, FeedbackProperties props,
                          PlatformTransactionManager txManager) {
        super(WorkerType.FEEDBACK, props.worker(), txManager);
        this.eventRepo = eventRepo;
        this.feedbackClient = feedbackClient;
        this.props = props;
    }

    @Scheduled(fixedDelayString = "${feedback.worker.poll-interval:5m}",
               initialDelayString = "${feedback.worker.initial-delay:30s}")
    public void scheduledRun() {
        requestRun("schedule");
    }

    @Override
    protected boolean processOne() {
        Optional<ClaimedEvent> claimed = eventRepo.claimNext();
        if (claimed.isEmpty()) {
            return false;
        }
        ClaimedEvent event = claimed.get();
        int attempt = event.attempts() + 1;

        try (LogContext ignored = LogContext.of(
                LogFields.CORRELATION_ID, event.correlationId(),
                LogFields.EVENT_ID, event.eventId(),
                LogFields.DOCUMENT_ID, event.documentId(),
                LogFields.CLIENT_ID, event.clientId(),
                LogFields.ATTEMPT, attempt)) {

            ClientConfig client = props.clients().get(event.clientId());
            if (client != null && !client.callbackEnabled()) {
                eventRepo.markComplete(event.eventId(), node);
                Actions.info(log, Actions.FEEDBACK_SEND, "skipped", "Callback disabled for client; event marked COMPLETE");
                return true;
            }

            long start = System.nanoTime();
            try {
                if (client == null) {
                    throw new IllegalStateException("No callback configured for client '" + event.clientId() + "'");
                }
                feedbackClient.send(event, client);
                eventRepo.markComplete(event.eventId(), node);
                Actions.info(log, Actions.FEEDBACK_SEND, "success", "Feedback callback delivered",
                        LogFields.DURATION_MS, ms(start), "callbackUrl", client.callbackUrl());
            } catch (Exception e) {
                handleFailure(event, attempt, e, ms(start));
            }
            return true;
        }
    }

    private void handleFailure(ClaimedEvent event, int attempt, Exception e, long durationMs) {
        String error = describe(e);
        if (attempt >= settings().maxAttempts()) {
            eventRepo.markFailed(event.eventId(), node, error);
            Actions.error(log, Actions.FEEDBACK_SEND, "failed",
                    "Callback FAILED permanently; needs manual re-drive", null,
                    "error", error, LogFields.DURATION_MS, durationMs);
        } else {
            long delay = settings().backoffSeconds(attempt);
            eventRepo.scheduleRetry(event.eventId(), node, error, delay);
            Actions.warn(log, Actions.FEEDBACK_SEND, "retry", "Callback failed; retry scheduled",
                    "error", error, "retryInSeconds", delay, LogFields.DURATION_MS, durationMs);
        }
    }

    static String describe(Exception e) {
        if (e instanceof RestClientResponseException r) {
            return "HTTP " + r.getStatusCode().value() + " " + r.getStatusText();
        }
        return e.getClass().getSimpleName() + ": " + e.getMessage();
    }

    private static long ms(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}
