package com.example.docservice.longtermstorage;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.PreparedStatement;
import java.util.Optional;

/**
 * SQL for the long-term storage worker. Same locking rules as FeedbackEventRepository:
 * one row per transaction, cursor + fetchSize 1 instead of ROWNUM (see that class for why), and
 * every method must run inside the worker's transaction.
 */
@Repository
public class LongTermStorageQueueRepository {

    static final String CLAIM_SQL = """
            SELECT a.long_term_storage_id, a.document_id, a.client_id, a.attempts, a.reason, a.correlation_id,
                   d.file_name, d.file_path, d.file_size, d.sha256, d.source_type, d.external_ref
              FROM long_term_storage a
              JOIN document d ON d.document_id = a.document_id
             WHERE a.status = 'PENDING'
               AND a.next_attempt_at <= SYSTIMESTAMP
             ORDER BY a.long_term_storage_id
               FOR UPDATE OF a.status SKIP LOCKED
            """;

    private static final String COMPLETE_SQL = """
            UPDATE long_term_storage
               SET status = 'COMPLETED',
                   attempts = attempts + 1,
                   storage_reference = :ref,
                   last_error = NULL,
                   processed_by = :node,
                   completed_at = SYSTIMESTAMP,
                   updated_at = SYSTIMESTAMP
             WHERE long_term_storage_id = :id
            """;

    private static final String RETRY_SQL = """
            UPDATE long_term_storage
               SET attempts = attempts + 1,
                   last_error = :error,
                   processed_by = :node,
                   next_attempt_at = SYSTIMESTAMP + NUMTODSINTERVAL(:delaySeconds, 'SECOND'),
                   updated_at = SYSTIMESTAMP
             WHERE long_term_storage_id = :id
            """;

    private static final String FAIL_SQL = """
            UPDATE long_term_storage
               SET status = 'FAILED',
                   attempts = attempts + 1,
                   last_error = :error,
                   processed_by = :node,
                   updated_at = SYSTIMESTAMP
             WHERE long_term_storage_id = :id
            """;

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;

    public LongTermStorageQueueRepository(JdbcTemplate jdbc, NamedParameterJdbcTemplate named) {
        this.jdbc = jdbc;
        this.named = named;
    }

    /** Locks and returns the oldest due PENDING long-term storage nobody else holds. Once per transaction. */
    public Optional<ClaimedLongTermStorage> claimNext() {
        requireTransaction();
        ClaimedLongTermStorage row = jdbc.query(con -> {
            PreparedStatement ps = con.prepareStatement(CLAIM_SQL);
            ps.setFetchSize(1);
            ps.setMaxRows(1);
            return ps;
        }, (ResultSetExtractor<ClaimedLongTermStorage>) rs -> rs.next()
                ? new ClaimedLongTermStorage(
                        rs.getLong("long_term_storage_id"),
                        rs.getString("document_id"),
                        rs.getString("client_id"),
                        rs.getInt("attempts"),
                        rs.getString("reason"),
                        rs.getString("correlation_id"),
                        rs.getString("file_name"),
                        rs.getString("file_path"),
                        rs.getLong("file_size"),
                        rs.getString("sha256"),
                        rs.getString("source_type"),
                        rs.getString("external_ref"))
                : null);
        return Optional.ofNullable(row);
    }

    public void markCompleted(long longTermStorageId, String node, String storageReference) {
        requireTransaction();
        named.update(COMPLETE_SQL, new MapSqlParameterSource()
                .addValue("id", longTermStorageId)
                .addValue("node", node)
                .addValue("ref", storageReference));
    }

    public void scheduleRetry(long longTermStorageId, String node, String error, long delaySeconds) {
        requireTransaction();
        named.update(RETRY_SQL, new MapSqlParameterSource()
                .addValue("id", longTermStorageId)
                .addValue("node", node)
                .addValue("error", truncate(error))
                .addValue("delaySeconds", delaySeconds));
    }

    public void markFailed(long longTermStorageId, String node, String error) {
        requireTransaction();
        named.update(FAIL_SQL, new MapSqlParameterSource()
                .addValue("id", longTermStorageId)
                .addValue("node", node)
                .addValue("error", truncate(error)));
    }

    private static void requireTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Long-term storage SQL must run inside a transaction (the row lock depends on it)");
        }
    }

    private static String truncate(String s) {
        if (s == null) {
            return null;
        }
        return s.length() <= 1000 ? s : s.substring(0, 1000);
    }
}
