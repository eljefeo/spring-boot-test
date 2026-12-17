package com.example.docservice.common.logging;

/**
 * MDC / JSON field names used across the app. Keep them stable: Splunk searches, dashboards and
 * alerts are built on these names.
 */
public final class LogFields {

    private LogFields() {
    }

    /** Id tying together one API request and all background work it caused. */
    public static final String CORRELATION_ID = "correlationId";
    /** Client the request acts for (document owner). */
    public static final String CLIENT_ID = "clientId";
    /** Apigee app that actually called (e.g. docsvc-merge when acting on behalf of a client). */
    public static final String CALLER_ID = "callerId";
    public static final String DOCUMENT_ID = "documentId";
    public static final String EVENT_ID = "eventId";
    public static final String LONG_TERM_STORAGE_ID = "longTermStorageId";
    public static final String MERGE_ID = "mergeId";
    public static final String DOCUMENT_GROUP_ID = "documentGroupId";

    /** What happened, e.g. document.store, feedback.send, long-term-storage.send. See {@link Actions}. */
    public static final String ACTION = "action";
    /** success | failure | retry | failed | rejected | started | skipped */
    public static final String OUTCOME = "outcome";
    public static final String DURATION_MS = "durationMs";

    public static final String HTTP_METHOD = "httpMethod";
    public static final String HTTP_PATH = "httpPath";
    public static final String HTTP_STATUS = "httpStatus";

    /** feedback | long-term-storage | merge */
    public static final String WORKER = "worker";
    /** Id of one worker run, to group everything a run did. */
    public static final String RUN_ID = "runId";
    /** schedule | on-demand:<reason> */
    public static final String TRIGGER = "trigger";
    public static final String ATTEMPT = "attempt";
}
