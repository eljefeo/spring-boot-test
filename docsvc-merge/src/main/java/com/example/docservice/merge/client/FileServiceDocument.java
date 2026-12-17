package com.example.docservice.merge.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;

/**
 * Document metadata as returned by the file service API (its DocumentResponse). Unknown fields are ignored,
 * so the file service can add fields without breaking merge.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record FileServiceDocument(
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
}
