package com.example.docservice.common.logging;

import org.slf4j.Logger;

/**
 * One log line per business action, always with "action" and "outcome" fields, plus any extra
 * key/value pairs. The message text repeats them as key=value so the plain-text console log is
 * searchable too.
 *
 * <pre>
 * Actions.info(log, Actions.DOCUMENT_STORE, "success", "Document stored", "sizeBytes", size);
 * </pre>
 */
public final class Actions {

    private Actions() {
    }

    // ---- action names (Splunk: action=...) ----
    public static final String HTTP_REQUEST = "http.request";
    public static final String DOCUMENT_STORE = "document.store";
    public static final String DOCUMENT_REGISTER = "document.register";
    public static final String DOCUMENT_GET = "document.get";
    public static final String DOCUMENT_DOWNLOAD = "document.download";
    public static final String DOCUMENT_LIST = "document.list";
    public static final String MERGE_PDF = "merge.pdf";
    public static final String MERGE_REQUEST = "merge.request";
    public static final String MERGE_PROCESS = "merge.process";
    public static final String FILE_API_CALL = "file-api.call";
    public static final String TOKEN_FETCH = "oauth.token";
    public static final String LONG_TERM_STORAGE_REQUEST = "long-term-storage.request";
    public static final String LONG_TERM_STORAGE_SEND = "long-term-storage.send";
    public static final String FEEDBACK_SEND = "feedback.send";
    public static final String WORKER_TRIGGER = "worker.trigger";
    public static final String WORKER_RUN = "worker.run";
    public static final String AUTH = "auth.client-certificate";

    public static void info(Logger log, String action, String outcome, String message, Object... kv) {
        try (LogContext ignored = LogContext.of(kv).and(LogFields.ACTION, action, LogFields.OUTCOME, outcome)) {
            log.info("{} action={} outcome={}{}", message, action, outcome, render(kv));
        }
    }

    public static void warn(Logger log, String action, String outcome, String message, Object... kv) {
        try (LogContext ignored = LogContext.of(kv).and(LogFields.ACTION, action, LogFields.OUTCOME, outcome)) {
            log.warn("{} action={} outcome={}{}", message, action, outcome, render(kv));
        }
    }

    public static void error(Logger log, String action, String outcome, String message, Throwable t, Object... kv) {
        try (LogContext ignored = LogContext.of(kv).and(LogFields.ACTION, action, LogFields.OUTCOME, outcome)) {
            log.error("{} action={} outcome={}{}", message, action, outcome, render(kv), t);
        }
    }

    private static String render(Object[] kv) {
        if (kv.length == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            if (kv[i + 1] != null) {
                sb.append(' ').append(kv[i]).append('=').append(kv[i + 1]);
            }
        }
        return sb.toString();
    }
}
