package com.example.docservice.file.api;

import com.example.docservice.file.domain.Document;

import java.time.Instant;

public record DocumentResponse(
        String documentId,
        String documentGroupId,
        String clientId,
        String fileName,
        String contentType,
        long fileSize,
        String sha256,
        String sourceType,
        String externalRef,
        String submittedBy,
        Instant createdAt) {

    public static DocumentResponse from(Document d) {
        return new DocumentResponse(d.getDocumentId(), d.getDocumentGroupId(), d.getClientId(), d.getFileName(), d.getContentType(),
                d.getFileSize(), d.getSha256(), d.getSourceType().name(), d.getExternalRef(), d.getSubmittedBy(), d.getCreatedAt());
    }
}
