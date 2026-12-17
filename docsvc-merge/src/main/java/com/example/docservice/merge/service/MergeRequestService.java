package com.example.docservice.merge.service;

import com.example.docservice.merge.domain.MergeRequest;
import com.example.docservice.merge.repository.MergeRequestRepository;
import com.example.docservice.common.BadRequestException;
import com.example.docservice.common.NotFoundException;
import com.example.docservice.common.logging.Actions;
import com.example.docservice.common.logging.LogContext;
import com.example.docservice.common.logging.LogFields;
import com.example.docservice.common.logging.RequestLoggingFilter;
import com.example.docservice.config.MergeServiceProperties;
import com.example.docservice.worker.WorkRequestedEvent;
import com.example.docservice.worker.WorkerType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Accepts merge requests (API side):
 *
 *   1. validate the request
 *   2. repeat of an earlier Idempotency-Key from this client? -> return that merge
 *   3. check access through the file service: every document exists, the client can access it, and it is
 *      in the requested document group (DocumentGroupCheck)
 *   4. insert MERGE_REQUEST (PENDING) + MERGE_REQUEST_DOCUMENT rows in one transaction, and publish a
 *      WorkRequestedEvent -> after commit the merge worker on this server starts immediately
 *      (otherwise the 5-minute run picks it up)
 */
@Service
public class MergeRequestService {

    private static final Logger log = LoggerFactory.getLogger(MergeRequestService.class);

    private final MergeRequestRepository repo;
    private final DocumentGroupCheck groupCheck;
    private final MergeServiceProperties props;
    private final TransactionTemplate tx;
    private final ApplicationEventPublisher publisher;

    public MergeRequestService(MergeRequestRepository repo, DocumentGroupCheck groupCheck, MergeServiceProperties props,
                                   TransactionTemplate tx, ApplicationEventPublisher publisher) {
        this.repo = repo;
        this.groupCheck = groupCheck;
        this.props = props;
        this.tx = tx;
        this.publisher = publisher;
    }

    public record NewMerge(String documentGroupId, List<String> documentIds, String outputFilename,
                               String externalRef) {
    }

    /** @param created false when an earlier request with the same Idempotency-Key was returned */
    public record SubmitResult(MergeRequest mergeRequest, boolean created) {
    }

    public SubmitResult submit(String clientId, NewMerge req, String idempotencyKey) {
        // 1.
        if (req.documentIds() == null || req.documentIds().isEmpty()) {
            throw new BadRequestException("documentIds must not be empty");
        }
        if (req.documentIds().size() > props.maxDocuments()) {
            throw new BadRequestException("At most " + props.maxDocuments() + " documents per merge");
        }
        String fileName = StringUtils.hasText(req.outputFilename()) ? req.outputFilename().trim() : "merged.pdf";

        try (LogContext ignored = LogContext.of(LogFields.CLIENT_ID, clientId,
                LogFields.DOCUMENT_GROUP_ID, req.documentGroupId())) {
            // 2.
            if (idempotencyKey != null) {
                Optional<MergeRequest> earlier = repo.findByIdempotencyKey(clientId, idempotencyKey);
                if (earlier.isPresent()) {
                    Actions.info(log, Actions.MERGE_REQUEST, "skipped", "Repeat of an earlier merge request",
                            LogFields.MERGE_ID, earlier.get().mergeId(), "idempotencyKey", idempotencyKey);
                    return new SubmitResult(earlier.get(), false);
                }
            }

            // 3. throws 404 / 400 if the client may not merge these documents
            groupCheck.verify(clientId, req.documentGroupId(), req.documentIds());

            // 4.
            String mergeId = UUID.randomUUID().toString();
            String correlationId = RequestLoggingFilter.currentCorrelationId();
            try {
                tx.executeWithoutResult(status -> {
                    repo.insert(mergeId, clientId, req.documentGroupId(), fileName, req.externalRef(),
                            idempotencyKey, correlationId, req.documentIds());
                    publisher.publishEvent(new WorkRequestedEvent(WorkerType.MERGE, "merge-requested"));
                });
            } catch (DataIntegrityViolationException race) {
                // Same Idempotency-Key arrived on both servers at the same moment (ux_merge_request_idempotency).
                if (idempotencyKey != null) {
                    Optional<MergeRequest> winner = repo.findByIdempotencyKey(clientId, idempotencyKey);
                    if (winner.isPresent()) {
                        return new SubmitResult(winner.get(), false);
                    }
                }
                throw race;
            }
            Actions.info(log, Actions.MERGE_REQUEST, "success", "Merge accepted",
                    LogFields.MERGE_ID, mergeId, "sourceCount", req.documentIds().size(),
                    "outputFilename", fileName, "externalRef", req.externalRef());
            return new SubmitResult(repo.findById(mergeId).orElseThrow(), true);
        }
    }

    /** The client's own merge; 404 for anyone else's. */
    public MergeRequest get(String clientId, String mergeId) {
        return repo.findById(mergeId)
                .filter(c -> c.clientId().equals(clientId))
                .orElseThrow(() -> new NotFoundException("Merge " + mergeId + " not found"));
    }
}
