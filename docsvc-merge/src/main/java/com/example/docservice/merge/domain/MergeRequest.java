package com.example.docservice.merge.domain;

import java.time.Instant;
import java.util.List;

/** A MERGE_REQUEST row as shown to the client (plus its ordered source document ids). */
public record MergeRequest(
        String mergeId,
        String clientId,
        String documentGroupId,
        String outputFilename,
        String externalRef,
        MergeStatus status,
        int attempts,
        int sourceCount,
        Integer pageCount,
        String outputDocumentId,
        String errorCode,
        String lastError,
        Instant nextAttemptAt,
        Instant createdAt,
        Instant startedAt,
        Instant completedAt,
        List<String> documentIds) {
}
