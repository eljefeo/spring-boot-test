package com.example.docservice.file.service;

import com.example.docservice.common.BadRequestException;
import com.example.docservice.common.NotFoundException;
import com.example.docservice.config.FeedbackProperties;
import com.example.docservice.config.FileServiceProperties;
import com.example.docservice.file.access.DocumentAccessService;
import com.example.docservice.file.domain.Document;
import com.example.docservice.file.domain.DocumentEvent;
import com.example.docservice.file.domain.SourceType;
import com.example.docservice.file.repository.DocumentEventRepository;
import com.example.docservice.file.repository.DocumentRepository;
import com.example.docservice.file.service.DocumentStorageService.StoredFile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.example.docservice.common.logging.Actions;
import com.example.docservice.common.logging.LogContext;
import com.example.docservice.common.logging.LogFields;
import com.example.docservice.common.logging.RequestLoggingFilter;
import com.example.docservice.worker.WorkRequestedEvent;
import com.example.docservice.worker.WorkerType;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * File service: the single entry point for registering a document. Every upload, from a client or
 * from the merge service (through Apigee, on behalf of a client), goes through
 * {@link #registerDocument}, so every document gets exactly one DOCUMENT_STORED event, written in
 * the same DB transaction as the DOCUMENT row.
 *
 * Idempotency: a caller may send an Idempotency-Key. A repeat of the same key for the same client
 * returns the document created the first time instead of storing a second copy (and firing a second
 * callback). The merge service relies on this to retry uploads safely.
 */
@Service
public class FileService {

    private static final Logger log = LoggerFactory.getLogger(FileService.class);

    private final DocumentStorageService storage;
    private final DocumentRepository documents;
    private final DocumentEventRepository events;
    private final TransactionTemplate tx;
    private final FileServiceProperties props;
    private final FeedbackProperties feedback;
    private final ApplicationEventPublisher publisher;
    private final DocumentAccessService access;
    private final String nodeName;

    public FileService(DocumentStorageService storage, DocumentRepository documents,
                       DocumentEventRepository events, TransactionTemplate tx, FileServiceProperties props,
                       FeedbackProperties feedback, ApplicationEventPublisher publisher,
                       DocumentAccessService access) {
        this.storage = storage;
        this.documents = documents;
        this.events = events;
        this.tx = tx;
        this.props = props;
        this.feedback = feedback;
        this.publisher = publisher;
        this.access = access;
        this.nodeName = hostName();
    }

    /**
     * @param documentGroupId group the document goes into; the client must have access to it
     * @param clientId        client the upload is for (the end client); gets the callback
     * @param submittedBy     Apigee app that called (differs from clientId when merge acts for a client)
     * @param idempotencyKey  optional; repeats with the same key return the first document
     */
    public record NewDocument(String documentGroupId, String clientId, String submittedBy, String fileName,
                              SourceType sourceType, String externalRef, String idempotencyKey) {
    }

    /** @param created false when an earlier upload with the same idempotency key was returned */
    public record RegisterResult(Document document, boolean created) {
    }

    /**
     * 1. stream the PDF to the NAS (outside any DB transaction - can be slow)
     * 2. in ONE transaction insert DOCUMENT + DOCUMENT_EVENTS(PENDING)
     * 3. if the DB insert fails, remove the file again
     * A crash between 1 and 2 can leave an orphan file but never a DB row without a file.
     */
    public RegisterResult registerDocument(NewDocument req, InputStream content) {
        if (!feedback.isKnownClient(req.clientId())) {
            Actions.warn(log, Actions.DOCUMENT_REGISTER, "rejected", "Unknown client; no callback configured",
                    LogFields.CLIENT_ID, req.clientId());
            throw new BadRequestException("Unknown client '" + req.clientId() + "': no callback configured");
        }
        access.requireGroupAccess(req.clientId(), req.documentGroupId());
        if (req.idempotencyKey() != null) {
            Optional<Document> earlier = documents.findByClientIdAndIdempotencyKey(req.clientId(), req.idempotencyKey());
            if (earlier.isPresent()) {
                Actions.info(log, Actions.DOCUMENT_REGISTER, "skipped", "Repeat of an earlier upload; returning it",
                        LogFields.DOCUMENT_ID, earlier.get().getDocumentId(), LogFields.CLIENT_ID, req.clientId(),
                        "idempotencyKey", req.idempotencyKey());
                return new RegisterResult(earlier.get(), false);
            }
        }
        String fileName = cleanFileName(req.fileName());
        String documentId = UUID.randomUUID().toString();
        String correlationId = RequestLoggingFilter.currentCorrelationId();

        try (LogContext ignored = LogContext.of(LogFields.DOCUMENT_ID, documentId, LogFields.CLIENT_ID, req.clientId(),
                LogFields.DOCUMENT_GROUP_ID, req.documentGroupId())) {
            long start = System.nanoTime();
            StoredFile stored;
            try {
                stored = storage.store(req.clientId(), documentId, content);
            } catch (RuntimeException e) {
                Actions.warn(log, Actions.DOCUMENT_STORE, "failure", "Writing document to NAS failed",
                        "error", e.getMessage(), "sourceType", req.sourceType());
                throw e;
            }
            Actions.info(log, Actions.DOCUMENT_STORE, "success", "Document written to NAS",
                    "filePath", stored.relativePath(), "sizeBytes", stored.size(),
                    LogFields.DURATION_MS, (System.nanoTime() - start) / 1_000_000);

            try {
                Document saved = tx.execute(status -> {
                    Document doc = documents.save(new Document(documentId, req.documentGroupId(), req.clientId(), fileName,
                            stored.relativePath(), "application/pdf", stored.size(), stored.sha256(),
                            req.sourceType(), req.externalRef(), Instant.now(), nodeName,
                            req.idempotencyKey(), req.submittedBy()));
                    events.save(DocumentEvent.documentStored(documentId, req.clientId(), correlationId));
                    // Wakes the feedback worker on this server once this transaction has committed.
                    publisher.publishEvent(new WorkRequestedEvent(WorkerType.FEEDBACK, "document-stored"));
                    return doc;
                });
                Actions.info(log, Actions.DOCUMENT_REGISTER, "success", "Document registered; callback queued",
                        "sourceType", req.sourceType(), "fileName", fileName, "sizeBytes", stored.size(),
                        "externalRef", req.externalRef(), "submittedBy", req.submittedBy());
                return new RegisterResult(saved, true);
            } catch (DataIntegrityViolationException e) {
                // Same idempotency key arrived twice at the same moment (e.g. on both servers).
                storage.delete(stored.relativePath());
                if (req.idempotencyKey() != null) {
                    Optional<Document> winner = documents.findByClientIdAndIdempotencyKey(req.clientId(), req.idempotencyKey());
                    if (winner.isPresent()) {
                        Actions.info(log, Actions.DOCUMENT_REGISTER, "skipped",
                                "Concurrent repeat upload; returning the first one",
                                "firstDocumentId", winner.get().getDocumentId(), "idempotencyKey", req.idempotencyKey());
                        return new RegisterResult(winner.get(), false);
                    }
                }
                Actions.error(log, Actions.DOCUMENT_REGISTER, "failure",
                        "DB insert failed; NAS file removed", e, "filePath", stored.relativePath());
                throw e;
            } catch (RuntimeException e) {
                storage.delete(stored.relativePath());
                Actions.error(log, Actions.DOCUMENT_REGISTER, "failure",
                        "DB insert failed; NAS file removed", e, "filePath", stored.relativePath());
                throw e;
            }
        }
    }

    public Document getDocument(String documentId) {
        return documents.findById(documentId)
                .orElseThrow(() -> new NotFoundException("Document " + documentId + " not found"));
    }

    /** Documents in the groups this client can access, optionally narrowed to one group. */
    public Page<Document> listDocuments(String clientId, String documentGroupId, Pageable pageable) {
        List<String> groups = access.groupsFor(clientId);
        if (documentGroupId != null) {
            groups = groups.contains(documentGroupId) ? List.of(documentGroupId) : List.of();
        }
        if (groups.isEmpty()) {
            return Page.empty(pageable);
        }
        return documents.findByDocumentGroupIdIn(groups, pageable);
    }

    /** Documents among {@code documentIds} that exist AND this client can access (others are left out). */
    public List<Document> accessibleDocuments(String clientId, List<String> documentIds) {
        List<String> groups = access.groupsFor(clientId);
        return documents.findAllById(documentIds).stream()
                .filter(d -> groups.contains(d.getDocumentGroupId()))
                .toList();
    }

    /** One document the client can access; 404 otherwise. */
    public Document getAccessibleDocument(String clientId, String documentId) {
        Document doc = getDocument(documentId);
        access.requireDocumentAccess(clientId, doc);
        return doc;
    }

    public List<DocumentEvent> getEvents(String documentId) {
        return events.findByDocumentIdOrderByEventIdAsc(documentId);
    }

    /** URL clients use (through Apigee) for a document's metadata. */
    public URI publicDocumentUri(String documentId) {
        return UriComponentsBuilder.fromUri(props.publicBaseUrl())
                .path("/file/v1/documents/{id}").buildAndExpand(documentId).toUri();
    }

    /** URL clients use (through Apigee) to download a document. Sent in the callback. */
    public URI publicContentUri(String documentId) {
        return UriComponentsBuilder.fromUri(props.publicBaseUrl())
                .path("/file/v1/documents/{id}/content").buildAndExpand(documentId).toUri();
    }

    public Path resolveFile(Document doc) {
        Path p = storage.resolve(doc.getFilePath());
        if (!Files.isReadable(p)) {
            throw new NotFoundException("File for document " + doc.getDocumentId() + " is missing from storage");
        }
        return p;
    }

    private static String cleanFileName(String name) {
        if (!StringUtils.hasText(name)) {
            return "document.pdf";
        }
        // Drop control characters and any client-side directory part.
        String base = name.replaceAll("[\\p{Cntrl}\"]", "").replace('\\', '/');
        base = base.substring(base.lastIndexOf('/') + 1).trim();
        if (base.length() > 255) {
            base = base.substring(base.length() - 255);
        }
        return base.isEmpty() ? "document.pdf" : base;
    }

    private static String hostName() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "unknown";
        }
    }
}
