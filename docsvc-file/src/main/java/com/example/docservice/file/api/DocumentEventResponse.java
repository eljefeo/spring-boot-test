package com.example.docservice.file.api;

import com.example.docservice.file.domain.DocumentEvent;

import java.time.Instant;

public record DocumentEventResponse(
        Long eventId,
        String eventType,
        String status,
        int attempts,
        Instant nextAttemptAt,
        String lastError,
        Instant createdAt,
        Instant completedAt) {

    public static DocumentEventResponse from(DocumentEvent e) {
        return new DocumentEventResponse(e.getEventId(), e.getEventType(), e.getStatus().name(), e.getAttempts(),
                e.getNextAttemptAt(), e.getLastError(), e.getCreatedAt(), e.getCompletedAt());
    }
}
