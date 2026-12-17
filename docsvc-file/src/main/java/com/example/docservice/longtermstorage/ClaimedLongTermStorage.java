package com.example.docservice.longtermstorage;

/** An LONG_TERM_STORAGE row this transaction has locked, joined with its document's details. */
public record ClaimedLongTermStorage(
        long longTermStorageId,
        String documentId,
        String clientId,
        int attempts,
        String reason,
        String correlationId,
        String fileName,
        String filePath,
        long fileSize,
        String sha256,
        String sourceType,
        String externalRef) {
}
