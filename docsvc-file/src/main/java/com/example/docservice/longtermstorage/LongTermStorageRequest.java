package com.example.docservice.longtermstorage;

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
 * LONG_TERM_STORAGE row. Inserted through JPA by {@link LongTermStorageService}; afterwards only the long-term storage worker
 * changes it, with plain SQL ({@link LongTermStorageQueueRepository}). Timestamps come from Oracle defaults.
 */
@Entity
@Table(name = "LONG_TERM_STORAGE")
public class LongTermStorageRequest {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "LONG_TERM_STORAGE_ID")
    private Long longTermStorageId;

    @Column(name = "DOCUMENT_ID", nullable = false, length = 36)
    private String documentId;

    @Column(name = "CLIENT_ID", nullable = false, length = 64)
    private String clientId;

    @Enumerated(EnumType.STRING)
    @Column(name = "STATUS", nullable = false, length = 20)
    private LongTermStorageStatus status;

    @Column(name = "ATTEMPTS", nullable = false)
    private int attempts;

    @Column(name = "NEXT_ATTEMPT_AT", insertable = false, updatable = false)
    private Instant nextAttemptAt;

    @Column(name = "REASON")
    private String reason;

    @Column(name = "STORAGE_REFERENCE")
    private String storageReference;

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

    protected LongTermStorageRequest() {
    }

    public static LongTermStorageRequest pending(String documentId, String clientId, String reason, String correlationId) {
        LongTermStorageRequest a = new LongTermStorageRequest();
        a.documentId = documentId;
        a.clientId = clientId;
        a.status = LongTermStorageStatus.PENDING;
        a.attempts = 0;
        a.reason = reason;
        a.correlationId = correlationId;
        return a;
    }

    public Long getLongTermStorageId() { return longTermStorageId; }
    public String getDocumentId() { return documentId; }
    public String getClientId() { return clientId; }
    public LongTermStorageStatus getStatus() { return status; }
    public int getAttempts() { return attempts; }
    public Instant getNextAttemptAt() { return nextAttemptAt; }
    public String getReason() { return reason; }
    public String getArchiveReference() { return storageReference; }
    public String getLastError() { return lastError; }
    public String getCorrelationId() { return correlationId; }
    public String getProcessedBy() { return processedBy; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Instant getCompletedAt() { return completedAt; }
}
