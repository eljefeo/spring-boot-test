package com.example.docservice.file.api;

import com.example.docservice.longtermstorage.LongTermStorageRequest;

import java.time.Instant;

public record LongTermStorageResponse(
        Long longTermStorageId,
        String documentId,
        String status,
        int attempts,
        String reason,
        String storageReference,
        String lastError,
        Instant nextAttemptAt,
        Instant createdAt,
        Instant completedAt) {

    public static LongTermStorageResponse from(LongTermStorageRequest a) {
        return new LongTermStorageResponse(a.getLongTermStorageId(), a.getDocumentId(), a.getStatus().name(), a.getAttempts(),
                a.getReason(), a.getArchiveReference(), a.getLastError(), a.getNextAttemptAt(),
                a.getCreatedAt(), a.getCompletedAt());
    }
}
