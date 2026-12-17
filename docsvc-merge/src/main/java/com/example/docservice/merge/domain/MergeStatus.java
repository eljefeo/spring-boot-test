package com.example.docservice.merge.domain;

public enum MergeStatus {
    /** Accepted by the API, waiting for the worker. */
    PENDING,
    /** Claimed by a worker; the lease says until when. A crashed worker's row is taken over after that. */
    PROCESSING,
    /** Merged and stored by the file service; output_document_id is set and the client gets the normal callback. */
    COMPLETED,
    /** Temporary failure (file service/Apigee unavailable...). Retried automatically at next_attempt_at. */
    ERROR,
    /** Permanent failure (no access, unreadable PDF, ...) or out of attempts. Needs a fix and a re-drive. */
    FAILED
}
