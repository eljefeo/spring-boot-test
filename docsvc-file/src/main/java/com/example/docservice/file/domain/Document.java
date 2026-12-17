package com.example.docservice.file.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import org.springframework.data.domain.Persistable;

import java.time.Instant;

@Entity
@Table(name = "DOCUMENT")
public class Document implements Persistable<String> {

    @Id
    @Column(name = "DOCUMENT_ID", length = 36)
    private String documentId;

    /** Access is by group: clients granted this group can see the document. */
    @Column(name = "DOCUMENT_GROUP_ID", nullable = false, length = 64)
    private String documentGroupId;

    /** Client that uploaded it (or that merge acted for); receives the callback. */
    @Column(name = "CLIENT_ID", nullable = false, length = 64)
    private String clientId;

    @Column(name = "FILE_NAME", nullable = false)
    private String fileName;

    /** Relative to file.storage.base-path. */
    @Column(name = "FILE_PATH", nullable = false, length = 1024)
    private String filePath;

    @Column(name = "CONTENT_TYPE", nullable = false, length = 100)
    private String contentType;

    @Column(name = "FILE_SIZE", nullable = false)
    private long fileSize;

    @Column(name = "SHA256", nullable = false, length = 64)
    private String sha256;

    @Enumerated(EnumType.STRING)
    @Column(name = "SOURCE_TYPE", nullable = false, length = 20)
    private SourceType sourceType;

    @Column(name = "EXTERNAL_REF")
    private String externalRef;

    @Column(name = "CREATED_AT", nullable = false)
    private Instant createdAt;

    @Column(name = "CREATED_BY_NODE", length = 100)
    private String createdByNode;

    /** Caller-supplied key; a repeat upload with the same key (same client) returns this document. */
    @Column(name = "IDEMPOTENCY_KEY", length = 100)
    private String idempotencyKey;

    /** Apigee app that uploaded it (e.g. docsvc-merge acting for the client). */
    @Column(name = "SUBMITTED_BY", length = 64)
    private String submittedBy;

    /** Id is assigned by us, so tell Spring Data to INSERT rather than SELECT-then-merge. */
    @Transient
    private boolean isNew = true;

    protected Document() {
    }

    public Document(String documentId, String documentGroupId, String clientId, String fileName, String filePath, String contentType,
                    long fileSize, String sha256, SourceType sourceType, String externalRef,
                    Instant createdAt, String createdByNode, String idempotencyKey, String submittedBy) {
        this.documentId = documentId;
        this.documentGroupId = documentGroupId;
        this.clientId = clientId;
        this.fileName = fileName;
        this.filePath = filePath;
        this.contentType = contentType;
        this.fileSize = fileSize;
        this.sha256 = sha256;
        this.sourceType = sourceType;
        this.externalRef = externalRef;
        this.createdAt = createdAt;
        this.createdByNode = createdByNode;
        this.idempotencyKey = idempotencyKey;
        this.submittedBy = submittedBy;
    }

    @PostLoad
    @PostPersist
    void markNotNew() {
        this.isNew = false;
    }

    @Override
    public String getId() {
        return documentId;
    }

    @Override
    public boolean isNew() {
        return isNew;
    }

    public String getDocumentId() { return documentId; }
    public String getDocumentGroupId() { return documentGroupId; }
    public String getClientId() { return clientId; }
    public String getFileName() { return fileName; }
    public String getFilePath() { return filePath; }
    public String getContentType() { return contentType; }
    public long getFileSize() { return fileSize; }
    public String getSha256() { return sha256; }
    public SourceType getSourceType() { return sourceType; }
    public String getExternalRef() { return externalRef; }
    public Instant getCreatedAt() { return createdAt; }
    public String getCreatedByNode() { return createdByNode; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public String getSubmittedBy() { return submittedBy; }
}
