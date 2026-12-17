package com.example.docservice.file.feedback;

/** A DOCUMENT_EVENTS row this transaction has locked, joined with its document's details. */
public record ClaimedEvent(
        long eventId,
        String documentId,
        String clientId,
        String eventType,
        int attempts,
        String fileName,
        long fileSize,
        String sha256,
        String externalRef,
        /** Correlation id of the API request that created the event, for end-to-end log tracing. */
        String correlationId) {
}
