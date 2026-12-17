package com.example.docservice.common.logging;

import org.slf4j.MDC;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Puts fields into the SLF4J MDC for a block of code and restores the previous values afterwards.
 * Every MDC field becomes a top-level JSON field in the Splunk log, so searches like
 * {@code index=docsvc documentId=9f1c...} work across the API, workers and both servers.
 *
 * <pre>
 * try (LogContext ignored = LogContext.of(LogFields.DOCUMENT_ID, id, LogFields.CLIENT_ID, client)) {
 *     ...
 * }
 * </pre>
 */
public final class LogContext implements AutoCloseable {

    private final Map<String, String> previous = new LinkedHashMap<>();

    private LogContext() {
    }

    /** @param keyValues alternating key, value; null values are skipped. */
    public static LogContext of(Object... keyValues) {
        return new LogContext().and(keyValues);
    }

    public LogContext and(Object... keyValues) {
        if (keyValues.length % 2 != 0) {
            throw new IllegalArgumentException("keyValues must be key/value pairs");
        }
        for (int i = 0; i < keyValues.length; i += 2) {
            String key = String.valueOf(keyValues[i]);
            Object value = keyValues[i + 1];
            if (value == null) {
                continue;
            }
            if (!previous.containsKey(key)) {
                previous.put(key, MDC.get(key));
            }
            MDC.put(key, String.valueOf(value));
        }
        return this;
    }

    @Override
    public void close() {
        previous.forEach((k, v) -> {
            if (v == null) {
                MDC.remove(k);
            } else {
                MDC.put(k, v);
            }
        });
    }
}
