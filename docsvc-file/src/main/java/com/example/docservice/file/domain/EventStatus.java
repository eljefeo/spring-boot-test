package com.example.docservice.file.domain;

public enum EventStatus {
    /** Waiting for (or between) callback attempts. */
    PENDING,
    /** Client acknowledged the callback with a 2xx. */
    COMPLETE,
    /** Gave up after feedback.worker.max-attempts; needs a manual re-drive. */
    FAILED
}
