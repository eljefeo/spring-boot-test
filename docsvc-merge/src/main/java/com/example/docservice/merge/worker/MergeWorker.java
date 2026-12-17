package com.example.docservice.merge.worker;

import com.example.docservice.merge.domain.ClaimedMerge;
import com.example.docservice.merge.repository.MergeRequestRepository;
import com.example.docservice.merge.service.MergeEngine;
import com.example.docservice.merge.service.PdfFileMerger;
import com.example.docservice.common.BadRequestException;
import com.example.docservice.common.ForbiddenException;
import com.example.docservice.common.NotFoundException;
import com.example.docservice.common.StorageException;
import com.example.docservice.common.UpstreamException;
import com.example.docservice.common.logging.Actions;
import com.example.docservice.common.logging.LogContext;
import com.example.docservice.common.logging.LogFields;
import com.example.docservice.config.MergeServiceProperties;
import com.example.docservice.worker.PollingWorker;
import com.example.docservice.worker.WorkerType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Optional;
import java.util.function.BooleanSupplier;

/**
 * Merge worker. Same engine as the file service's feedback and long-term storage workers: runs every
 * merge.worker.poll-interval (5 min) and immediately after a new request commits, on both servers.
 *
 * Because a merge can take minutes, it uses the claim-then-work style (see MergeRequestRepository):
 *
 *   tx 1  claim one row with SKIP LOCKED -> PROCESSING + lease        (commit; lock released)
 *   work  check access, download, merge, upload through Apigee       (no transaction)
 *   tx 2  COMPLETED | ERROR (retry later) | FAILED                    (only if we still hold the lease)
 *
 * Outcome rules:
 *   COMPLETED  file service stored the merged PDF; the client gets the normal DOCUMENT_STORED callback
 *   FAILED     permanent: a document is missing/not accessible (404), outside the group or too big (400),
 *              no access to the target group on upload (403), unreadable/encrypted PDF -> fixing the
 *              data or grants and re-driving is needed
 *   ERROR      temporary: file service/Apigee/token unavailable, local disk trouble, anything unexpected ->
 *              retried with backoff; becomes FAILED after merge.worker.max-attempts
 */
@Component
public class MergeWorker extends PollingWorker {

    private final MergeRequestRepository repo;
    private final MergeEngine engine;
    private final MergeServiceProperties props;
    private final TransactionTemplate shortTx;

    public MergeWorker(MergeRequestRepository repo, MergeEngine engine, MergeServiceProperties props,
                           PlatformTransactionManager txManager) {
        super(WorkerType.MERGE, props.worker(), txManager);
        this.repo = repo;
        this.engine = engine;
        this.props = props;
        this.shortTx = new TransactionTemplate(txManager);
        this.shortTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.shortTx.setTimeout(30);
    }

    @Scheduled(fixedDelayString = "${merge.worker.poll-interval:5m}",
               initialDelayString = "${merge.worker.initial-delay:40s}")
    public void scheduledRun() {
        requestRun("schedule");
    }

    /** Claim and result are short transactions of their own; the work in between holds no lock. */
    @Override
    protected boolean itemInTransaction() {
        return false;
    }

    @Override
    protected boolean processOne() {
        // tx 1: claim
        Optional<ClaimedMerge> claimed = shortTx.execute(s -> repo.claimNext(props.lease().toSeconds(), node));
        if (claimed == null || claimed.isEmpty()) {
            return false;
        }
        ClaimedMerge c = claimed.get();

        try (LogContext ignored = LogContext.of(
                LogFields.CORRELATION_ID, c.correlationId(),
                LogFields.MERGE_ID, c.mergeId(),
                LogFields.CLIENT_ID, c.clientId(),
                LogFields.DOCUMENT_GROUP_ID, c.documentGroupId(),
                LogFields.ATTEMPT, c.attempts())) {

            // A row that keeps coming back (e.g. a server crashing mid-merge every time) must stop eventually.
            if (c.attempts() > settings().maxAttempts()) {
                finish(() -> repo.markFailed(c, "TOO_MANY_ATTEMPTS", "Gave up after " + (c.attempts() - 1) + " attempts"));
                Actions.error(log, Actions.MERGE_PROCESS, "failed", "Merge FAILED: too many attempts", null);
                return true;
            }

            Actions.info(log, Actions.MERGE_PROCESS, "started", "Merge started",
                    "sourceCount", c.documentIds().size());
            long start = System.nanoTime();
            try {
                // work
                MergeEngine.Result result = engine.run(c);
                // tx 2: success
                boolean recorded = finish(() -> repo.markCompleted(c, result.document().documentId(), result.pageCount()));
                Actions.info(log, Actions.MERGE_PROCESS, recorded ? "success" : "skipped",
                        recorded ? "Merge COMPLETED; file service will send the client's callback"
                                 : "Merge finished but lease was lost; another worker owns the row",
                        LogFields.DOCUMENT_ID, result.document().documentId(), "pageCount", result.pageCount(),
                        LogFields.DURATION_MS, ms(start));
            } catch (Exception e) {
                handleFailure(c, e, ms(start));
            }
            return true;
        }
    }

    private void handleFailure(ClaimedMerge c, Exception e, long durationMs) {
        String code = errorCode(e);
        String message = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();

        if (isPermanent(e)) {
            finish(() -> repo.markFailed(c, code, message));
            Actions.warn(log, Actions.MERGE_PROCESS, "failed", "Merge FAILED (permanent)",
                    "errorCode", code, "error", message, LogFields.DURATION_MS, durationMs);
        } else if (c.attempts() >= settings().maxAttempts()) {
            finish(() -> repo.markFailed(c, code, "Out of attempts. Last error: " + message));
            Actions.error(log, Actions.MERGE_PROCESS, "failed", "Merge FAILED after max attempts", e,
                    "errorCode", code, LogFields.DURATION_MS, durationMs);
        } else {
            long delay = settings().backoffSeconds(c.attempts());
            finish(() -> repo.markError(c, code, message, delay));
            Actions.warn(log, Actions.MERGE_PROCESS, "retry", "Merge ERROR; retry scheduled",
                    "errorCode", code, "error", message, "retryInSeconds", delay, LogFields.DURATION_MS, durationMs);
        }
    }

    static boolean isPermanent(Exception e) {
        return e instanceof NotFoundException
                || e instanceof BadRequestException
                || e instanceof ForbiddenException
                || e instanceof PdfFileMerger.UnreadableSourceException;
    }

    static String errorCode(Exception e) {
        if (e instanceof NotFoundException) {
            return "DOCUMENT_NOT_ACCESSIBLE";
        }
        if (e instanceof ForbiddenException) {
            return "NO_GROUP_ACCESS";
        }
        if (e instanceof PdfFileMerger.UnreadableSourceException) {
            return "UNREADABLE_PDF";
        }
        if (e instanceof BadRequestException) {
            return "INVALID_REQUEST";
        }
        if (e instanceof UpstreamException) {
            return "UPSTREAM_ERROR";
        }
        if (e instanceof StorageException) {
            return "LOCAL_STORAGE_ERROR";
        }
        return "INTERNAL_ERROR";
    }

    /** tx 2. Returns false (and logs) when the lease was lost, i.e. another worker took the row over. */
    private boolean finish(BooleanSupplier update) {
        Boolean ok = shortTx.execute(s -> update.getAsBoolean());
        boolean recorded = Boolean.TRUE.equals(ok);
        if (!recorded) {
            log.warn("Result not recorded: lease expired and another worker took over (consider a longer merge.lease)");
        }
        return recorded;
    }

    private static long ms(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}
