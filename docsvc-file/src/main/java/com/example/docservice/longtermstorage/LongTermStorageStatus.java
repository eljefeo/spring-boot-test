package com.example.docservice.longtermstorage;

public enum LongTermStorageStatus {
    /** Waiting for (or between) attempts to send to the archive system. */
    PENDING,
    /** Archive system accepted the document. */
    COMPLETED,
    /** Gave up after long-term-storage.worker.max-attempts; needs a manual re-drive or a new request. */
    FAILED
}
