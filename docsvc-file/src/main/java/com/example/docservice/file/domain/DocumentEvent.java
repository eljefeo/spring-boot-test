package com.example.docservice.file.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * File service row. Inserted through JPA together with its Document; afterwards only the feedback worker
 * touches it, using plain SQL (see FeedbackEventRepository) so the SKIP LOCKED query is explicit.
 *
 * Timestamp columns are filled by Oracle defaults (SYSTIMESTAMP), never by the app servers' clocks.
 */
@Entity
@Table(name = "DOCUMENT_EVENTS")
public class DocumentEvent {

    public static final String TYPE_DOCUMENT_STORED = "DOCUMENT_STORED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "EVENT_ID")
    private Long eventId;

    @Column(name = "DOCUMENT_ID", nullable = false, length = 36)
    private String documentId;

    @Column(name = "CLIENT_ID", nullable = false, length = 64)
    private String clientId;

    @Column(name = "EVENT_TYPE", nullable = false, length = 40)
    private String eventType;

    @Enumerated(EnumType.STRING)
    @Column(name = "STATUS", nullable = false, length = 20)
    private EventStatus status;

    @Column(name = "ATTEMPTS", nullable = false)
    private int attempts;

    @Column(name = "NEXT_ATTEMPT_AT", insertable = false, updatable = false)
    private Instant nextAttemptAt;

    @Column(name = "LAST_ERROR", length = 2000)
    private String lastError;

    @Column(name = "CORRELATION_ID", length = 64)
    private String correlationId;

    @Column(name = "PROCESSED_BY", length = 100)
    private String processedBy;

    @Column(name = "CREATED_AT", insertable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "UPDATED_AT", insertable = false, updatable = false)
    private Instant updatedAt;

    @Column(name = "COMPLETED_AT", insertable = false, updatable = false)
    private Instant completedAt;

    protected DocumentEvent() {
    }

    public static DocumentEvent documentStored(String documentId, String clientId, String correlationId) {
        DocumentEvent e = new DocumentEvent();
        e.documentId = documentId;
        e.clientId = clientId;
        e.eventType = TYPE_DOCUMENT_STORED;
        e.status = EventStatus.PENDING;
        e.attempts = 0;
        e.correlationId = correlationId;
        return e;
    }

    public Long getEventId() { return eventId; }
    public String getDocumentId() { return documentId; }
    public String getClientId() { return clientId; }
    public String getEventType() { return eventType; }
    public EventStatus getStatus() { return status; }
    public int getAttempts() { return attempts; }
    public Instant getNextAttemptAt() { return nextAttemptAt; }
    public String getLastError() { return lastError; }
    public String getProcessedBy() { return processedBy; }
    public String getCorrelationId() { return correlationId; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Instant getCompletedAt() { return completedAt; }
}
