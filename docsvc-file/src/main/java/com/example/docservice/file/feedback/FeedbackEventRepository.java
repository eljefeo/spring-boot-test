package com.example.docservice.file.feedback;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.PreparedStatement;
import java.util.Optional;

/**
 * SQL for the feedback worker. Every method must run inside a transaction: the row lock taken by
 * {@link #claimNext()} is what stops the other server (and the other worker threads on this server)
 * from calling back the same event, and it is held until that transaction commits or rolls back.
 *
 * <h2>Why a cursor and not ROWNUM / FETCH FIRST</h2>
 * Oracle rejects FETCH FIRST together with FOR UPDATE, and "WHERE ROWNUM = 1 ... SKIP LOCKED" is a
 * trap: ROWNUM is applied before locked rows are skipped, so when server A holds the first row,
 * server B gets NO row at all instead of the second one. With SKIP LOCKED, Oracle locks rows as
 * they are fetched from the cursor, not when it is opened, so we open the full query and fetch
 * exactly one row (fetchSize = maxRows = 1). Only that row is locked; the rest stay free.
 */
@Repository
public class FeedbackEventRepository {

    static final String CLAIM_SQL = """
            SELECT e.event_id, e.document_id, e.client_id, e.event_type, e.attempts, e.correlation_id,
                   d.file_name, d.file_size, d.sha256, d.external_ref
              FROM document_events e
              JOIN document d ON d.document_id = e.document_id
             WHERE e.status = 'PENDING'
               AND e.next_attempt_at <= SYSTIMESTAMP
             ORDER BY e.event_id
               FOR UPDATE OF e.status SKIP LOCKED
            """;

    private static final String COMPLETE_SQL = """
            UPDATE document_events
               SET status = 'COMPLETE',
                   attempts = attempts + 1,
                   last_error = NULL,
                   processed_by = :node,
                   completed_at = SYSTIMESTAMP,
                   updated_at = SYSTIMESTAMP
             WHERE event_id = :id
            """;

    private static final String RETRY_SQL = """
            UPDATE document_events
               SET attempts = attempts + 1,
                   last_error = :error,
                   processed_by = :node,
                   next_attempt_at = SYSTIMESTAMP + NUMTODSINTERVAL(:delaySeconds, 'SECOND'),
                   updated_at = SYSTIMESTAMP
             WHERE event_id = :id
            """;

    private static final String FAIL_SQL = """
            UPDATE document_events
               SET status = 'FAILED',
                   attempts = attempts + 1,
                   last_error = :error,
                   processed_by = :node,
                   updated_at = SYSTIMESTAMP
             WHERE event_id = :id
            """;

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;

    public FeedbackEventRepository(JdbcTemplate jdbc, NamedParameterJdbcTemplate named) {
        this.jdbc = jdbc;
        this.named = named;
    }

    /**
     * Locks and returns the oldest due PENDING event that nobody else holds, or empty.
     * Call it once per transaction: Oracle only skips rows locked by OTHER sessions, so a second call
     * in the same transaction returns the row this transaction already holds.
     */
    public Optional<ClaimedEvent> claimNext() {
        requireTransaction();
        ClaimedEvent event = jdbc.query(con -> {
            PreparedStatement ps = con.prepareStatement(CLAIM_SQL);
            ps.setFetchSize(1);  // Oracle row prefetch = 1 -> only one row fetched, so only one row locked
            ps.setMaxRows(1);
            return ps;
        }, (ResultSetExtractor<ClaimedEvent>) rs -> rs.next()
                ? new ClaimedEvent(
                        rs.getLong("event_id"),
                        rs.getString("document_id"),
                        rs.getString("client_id"),
                        rs.getString("event_type"),
                        rs.getInt("attempts"),
                        rs.getString("file_name"),
                        rs.getLong("file_size"),
                        rs.getString("sha256"),
                        rs.getString("external_ref"),
                        rs.getString("correlation_id"))
                : null);
        return Optional.ofNullable(event);
    }

    public void markComplete(long eventId, String node) {
        requireTransaction();
        named.update(COMPLETE_SQL, new MapSqlParameterSource().addValue("id", eventId).addValue("node", node));
    }

    public void scheduleRetry(long eventId, String node, String error, long delaySeconds) {
        requireTransaction();
        named.update(RETRY_SQL, new MapSqlParameterSource()
                .addValue("id", eventId)
                .addValue("node", node)
                .addValue("error", truncate(error))
                .addValue("delaySeconds", delaySeconds));
    }

    public void markFailed(long eventId, String node, String error) {
        requireTransaction();
        named.update(FAIL_SQL, new MapSqlParameterSource()
                .addValue("id", eventId)
                .addValue("node", node)
                .addValue("error", truncate(error)));
    }

    private static void requireTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("File service event SQL must run inside a transaction (the row lock depends on it)");
        }
    }

    private static String truncate(String s) {
        if (s == null) {
            return null;
        }
        // column is VARCHAR2(2000 BYTE); 1000 chars keeps us safe with multi-byte text
        return s.length() <= 1000 ? s : s.substring(0, 1000);
    }
}
