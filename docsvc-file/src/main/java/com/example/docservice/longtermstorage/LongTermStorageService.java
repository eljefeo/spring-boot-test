package com.example.docservice.longtermstorage;

import com.example.docservice.common.logging.Actions;
import com.example.docservice.common.logging.LogContext;
import com.example.docservice.common.logging.LogFields;
import com.example.docservice.common.logging.RequestLoggingFilter;
import com.example.docservice.file.domain.Document;
import com.example.docservice.worker.WorkRequestedEvent;
import com.example.docservice.worker.WorkerType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.EnumSet;
import java.util.List;
import java.util.Optional;

/**
 * Accepts long-term storage requests: inserts a PENDING row into LONG_TERM_STORAGE and wakes the long-term storage worker
 * on this server as soon as the insert commits.
 *
 * Idempotent per document: if the document already has a PENDING or COMPLETED long-term storage, that one is
 * returned instead of creating another. A unique index on LONG_TERM_STORAGE enforces the same rule when both
 * servers receive the same request at the same moment.
 */
@Service
public class LongTermStorageService {

    private static final Logger log = LoggerFactory.getLogger(LongTermStorageService.class);
    private static final EnumSet<LongTermStorageStatus> ACTIVE = EnumSet.of(LongTermStorageStatus.PENDING, LongTermStorageStatus.COMPLETED);

    private final LongTermStorageRepository requests;
    private final TransactionTemplate tx;
    private final ApplicationEventPublisher publisher;

    public LongTermStorageService(LongTermStorageRepository requests, TransactionTemplate tx, ApplicationEventPublisher publisher) {
        this.requests = requests;
        this.tx = tx;
        this.publisher = publisher;
    }

    public record LongTermStorageRequestResult(LongTermStorageRequest longTermStorage, boolean created) {
    }

    /**
     * Caller must already have checked the client can access the document (its group).
     * @param clientId the client requesting long-term storage (may differ from the uploader in a shared group)
     */
    public LongTermStorageRequestResult requestLongTermStorage(Document doc, String clientId, String reason) {
        try (LogContext ignored = LogContext.of(LogFields.DOCUMENT_ID, doc.getDocumentId(),
                LogFields.CLIENT_ID, clientId)) {

            Optional<LongTermStorageRequest> existing = findActive(doc.getDocumentId());
            if (existing.isPresent()) {
                Actions.info(log, Actions.LONG_TERM_STORAGE_REQUEST, "skipped", "Long-term storage already requested for document",
                        LogFields.LONG_TERM_STORAGE_ID, existing.get().getLongTermStorageId(), "status", existing.get().getStatus());
                return new LongTermStorageRequestResult(existing.get(), false);
            }

            String correlationId = RequestLoggingFilter.currentCorrelationId();
            try {
                LongTermStorageRequest saved = tx.execute(status -> {
                    LongTermStorageRequest a = requests.save(LongTermStorageRequest.pending(doc.getDocumentId(), clientId, reason, correlationId));
                    publisher.publishEvent(new WorkRequestedEvent(WorkerType.LONG_TERM_STORAGE, "long-term-storage-requested"));
                    return a;
                });
                Actions.info(log, Actions.LONG_TERM_STORAGE_REQUEST, "success", "Long-term storage queued",
                        LogFields.LONG_TERM_STORAGE_ID, saved.getLongTermStorageId(), "reason", reason);
                return new LongTermStorageRequestResult(saved, true);
            } catch (DataIntegrityViolationException race) {
                // The other server inserted the active row a moment ago (ux_lts_active_doc).
                LongTermStorageRequest winner = findActive(doc.getDocumentId()).orElseThrow(() -> race);
                Actions.info(log, Actions.LONG_TERM_STORAGE_REQUEST, "skipped", "Concurrent long-term storage request; returning existing",
                        LogFields.LONG_TERM_STORAGE_ID, winner.getLongTermStorageId());
                return new LongTermStorageRequestResult(winner, false);
            }
        }
    }

    public List<LongTermStorageRequest> history(String documentId) {
        return requests.findByDocumentIdOrderByLongTermStorageIdDesc(documentId);
    }

    private Optional<LongTermStorageRequest> findActive(String documentId) {
        return requests.findFirstByDocumentIdAndStatusInOrderByLongTermStorageIdDesc(documentId, ACTIVE);
    }
}
