package com.example.docservice.common.logging;

import com.example.docservice.config.SecurityProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * First filter on every request:
 *  - logs clientId (who the request is for) and callerId (the Apigee app that called; differs when
 *    merge acts on behalf of a client);
 *  - takes the correlation id from X-Correlation-Id (have Apigee set it, e.g. from its message id) or
 *    generates one, echoes it back in the response, and puts it in the MDC for every log line;
 *  - stores it on the rows this request creates, so the feedback/long-term storage workers log it too;
 *  - writes one "http.request" line per request with method, path, status and duration.
 *
 * Health-check requests from the VIP are logged at DEBUG only, so they don't flood Splunk.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestLoggingFilter extends OncePerRequestFilter {

    public static final String CORRELATION_HEADER = "X-Correlation-Id";
    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9._:-]{1,64}");
    private static final Logger log = LoggerFactory.getLogger("docservice.access");

    private final SecurityProperties security;

    public RequestLoggingFilter(SecurityProperties security) {
        this.security = security;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String incoming = request.getHeader(CORRELATION_HEADER);
        String correlationId = incoming != null && SAFE_ID.matcher(incoming).matches()
                ? incoming : UUID.randomUUID().toString();
        // For log context only; authorisation is decided in ClientContext.
        String callerId = safe(request.getHeader(security.clientIdHeader()));
        String onBehalfOf = safe(request.getHeader(security.onBehalfOfHeader()));
        String clientId = onBehalfOf != null ? onBehalfOf : callerId;
        String path = request.getRequestURI().substring(request.getContextPath().length());

        response.setHeader(CORRELATION_HEADER, correlationId);
        long start = System.nanoTime();
        try (LogContext ignored = LogContext.of(
                LogFields.CORRELATION_ID, correlationId,
                LogFields.CLIENT_ID, clientId,
                LogFields.CALLER_ID, callerId,
                LogFields.HTTP_METHOD, request.getMethod(),
                LogFields.HTTP_PATH, path)) {
            try {
                chain.doFilter(request, response);
            } finally {
                long ms = (System.nanoTime() - start) / 1_000_000;
                int status = response.getStatus();
                String outcome = status < 400 ? "success" : status < 500 ? "rejected" : "failure";
                if (path.startsWith("/actuator/health")) {
                    if (log.isDebugEnabled()) {
                        log.debug("{} {} -> {} ({} ms)", request.getMethod(), path, status, ms);
                    }
                } else {
                    try (LogContext f = LogContext.of(
                            LogFields.ACTION, Actions.HTTP_REQUEST, LogFields.OUTCOME, outcome,
                            LogFields.HTTP_STATUS, status, LogFields.DURATION_MS, ms)) {
                        log.info("{} {} -> {} ({} ms) action={} outcome={}",
                                request.getMethod(), path, status, ms, Actions.HTTP_REQUEST, outcome);
                    }
                }
            }
        }
    }

    private static String safe(String v) {
        return v != null && SAFE_ID.matcher(v.trim()).matches() ? v.trim() : null;
    }

    /** Correlation id of the current request, or null outside a request (e.g. in a worker thread). */
    public static String currentCorrelationId() {
        return MDC.get(LogFields.CORRELATION_ID);
    }
}
