package com.example.docservice.worker;

public enum WorkerType {
    /** file-service: DOCUMENT_EVENTS -> client callback URLs (the feedback service). */
    FEEDBACK,
    /** file-service: LONG_TERM_STORAGE -> external archive system. */
    LONG_TERM_STORAGE,
    /** merge-service: MERGE_REQUEST -> merge -> upload to the file service through Apigee. */
    MERGE;

    /** Name used in URLs, config and logs: feedback | long-term-storage | merge. */
    public String id() {
        return name().toLowerCase().replace('_', '-');
    }

    public static WorkerType fromId(String id) {
        return valueOf(id.trim().toUpperCase().replace('-', '_'));
    }
}
