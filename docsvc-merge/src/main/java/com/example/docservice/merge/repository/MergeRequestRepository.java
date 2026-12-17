package com.example.docservice.merge.repository;

import com.example.docservice.merge.domain.ClaimedMerge;
import com.example.docservice.merge.domain.MergeRequest;
import com.example.docservice.merge.domain.MergeStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * SQL for MERGE_REQUEST / MERGE_REQUEST_DOCUMENT (merge's own schema).
 *
 * <h2>Claiming: lease instead of a long-held lock</h2>
 * A merge can take minutes, so the worker does NOT keep the row locked while it works:
 * <pre>
 *   tx 1:  SELECT ... FOR UPDATE SKIP LOCKED (one due row)
 *          UPDATE status='PROCESSING', lease_token=:t, lease_expires_at=SYSTIMESTAMP+lease   -> COMMIT
 *   work:  check access, download, merge, upload           (no transaction, no row lock)
 *   tx 2:  UPDATE status='COMPLETED'|'ERROR'|'FAILED' ... WHERE merge_id=:id AND lease_token=:t
 * </pre>
 * SKIP LOCKED keeps the two servers from claiming the same row during tx 1; afterwards the PROCESSING
 * status itself keeps other workers away until the lease expires. If the server dies mid-work, the
 * lease runs out and the row becomes claimable again. The lease_token check in tx 2 makes sure only
 * the current claimant records a result.
 *
 * Same Oracle rule as the file service workers: one row per transaction, fetched from a cursor with
 * fetchSize 1 (not ROWNUM / FETCH FIRST, see FeedbackEventRepository in the file service for why).
 */
@Repository
public class MergeRequestRepository {

    static final String CLAIM_SQL = """
            SELECT merge_id, client_id, document_group_id, output_filename, external_ref,
                   attempts, correlation_id
              FROM merge_request
             WHERE (status IN ('PENDING', 'ERROR') AND next_attempt_at <= SYSTIMESTAMP)
                OR (status = 'PROCESSING' AND lease_expires_at < SYSTIMESTAMP)
             ORDER BY created_at
               FOR UPDATE SKIP LOCKED
            """;

    private static final String MARK_PROCESSING_SQL = """
            UPDATE merge_request
               SET status = 'PROCESSING',
                   attempts = attempts + 1,
                   lease_token = :token,
                   lease_expires_at = SYSTIMESTAMP + NUMTODSINTERVAL(:leaseSeconds, 'SECOND'),
                   started_at = NVL(started_at, SYSTIMESTAMP),
                   processed_by = :node,
                   updated_at = SYSTIMESTAMP
             WHERE merge_id = :id
            """;

    private static final String COMPLETE_SQL = """
            UPDATE merge_request
               SET status = 'COMPLETED', output_document_id = :docId, page_count = :pages,
                   error_code = NULL, last_error = NULL, lease_token = NULL, lease_expires_at = NULL,
                   completed_at = SYSTIMESTAMP, updated_at = SYSTIMESTAMP
             WHERE merge_id = :id AND lease_token = :token
            """;

    private static final String ERROR_SQL = """
            UPDATE merge_request
               SET status = 'ERROR', error_code = :code, last_error = :error,
                   next_attempt_at = SYSTIMESTAMP + NUMTODSINTERVAL(:delaySeconds, 'SECOND'),
                   lease_token = NULL, lease_expires_at = NULL, updated_at = SYSTIMESTAMP
             WHERE merge_id = :id AND lease_token = :token
            """;

    private static final String FAIL_SQL = """
            UPDATE merge_request
               SET status = 'FAILED', error_code = :code, last_error = :error,
                   lease_token = NULL, lease_expires_at = NULL,
                   completed_at = SYSTIMESTAMP, updated_at = SYSTIMESTAMP
             WHERE merge_id = :id AND lease_token = :token
            """;

    private static final String SELECT_COLUMNS = """
            SELECT merge_id, client_id, document_group_id, output_filename, external_ref, status,
                   attempts, source_count, page_count, output_document_id, error_code, last_error,
                   next_attempt_at, created_at, started_at, completed_at
              FROM merge_request
            """;

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;

    public MergeRequestRepository(JdbcTemplate jdbc, NamedParameterJdbcTemplate named) {
        this.jdbc = jdbc;
        this.named = named;
    }

    // ---------------------------------------------------------------- API side

    /** Inserts the PENDING row and its ordered sources. Call inside a transaction. */
    public void insert(String mergeId, String clientId, String documentGroupId, String outputFilename,
                       String externalRef, String idempotencyKey, String correlationId, List<String> documentIds) {
        requireTransaction();
        named.update("""
                INSERT INTO merge_request (merge_id, client_id, document_group_id, output_filename, external_ref,
                                       idempotency_key, status, source_count, correlation_id)
                VALUES (:id, :client, :group, :file, :ref, :key, 'PENDING', :count, :corr)""",
                new MapSqlParameterSource()
                        .addValue("id", mergeId).addValue("client", clientId).addValue("group", documentGroupId)
                        .addValue("file", outputFilename).addValue("ref", externalRef).addValue("key", idempotencyKey)
                        .addValue("count", documentIds.size()).addValue("corr", correlationId));
        List<Object[]> rows = new ArrayList<>(documentIds.size());
        for (int i = 0; i < documentIds.size(); i++) {
            rows.add(new Object[]{mergeId, i + 1, documentIds.get(i)});   // seq = merge order, 1-based
        }
        jdbc.batchUpdate("INSERT INTO merge_request_document (merge_id, seq, document_id) VALUES (?, ?, ?)", rows);
    }

    public Optional<MergeRequest> findById(String mergeId) {
        List<MergeRequest> rows = jdbc.query(SELECT_COLUMNS + " WHERE merge_id = ?", this::mapMergeRequest, mergeId);
        return rows.stream().findFirst();
    }

    public Optional<MergeRequest> findByIdempotencyKey(String clientId, String idempotencyKey) {
        List<MergeRequest> rows = jdbc.query(SELECT_COLUMNS + " WHERE client_id = ? AND idempotency_key = ?",
                this::mapMergeRequest, clientId, idempotencyKey);
        return rows.stream().findFirst();
    }

    public List<String> documentIds(String mergeId) {
        return jdbc.queryForList("SELECT document_id FROM merge_request_document WHERE merge_id = ? ORDER BY seq",
                String.class, mergeId);
    }

    // ---------------------------------------------------------------- worker side

    /**
     * tx 1 of the worker: lock one claimable row (SKIP LOCKED), mark it PROCESSING with a new lease.
     * Must run inside a short transaction; commit right after.
     */
    public Optional<ClaimedMerge> claimNext(long leaseSeconds, String node) {
        requireTransaction();
        ClaimedMerge row = jdbc.query(con -> {
            PreparedStatement ps = con.prepareStatement(CLAIM_SQL);
            ps.setFetchSize(1);   // only the fetched row gets locked
            ps.setMaxRows(1);
            return ps;
        }, (ResultSetExtractor<ClaimedMerge>) rs -> rs.next()
                ? new ClaimedMerge(
                        rs.getString("merge_id"),
                        rs.getString("client_id"),
                        rs.getString("document_group_id"),
                        rs.getString("output_filename"),
                        rs.getString("external_ref"),
                        rs.getInt("attempts") + 1,
                        rs.getString("correlation_id"),
                        UUID.randomUUID().toString(),
                        List.of())
                : null);
        if (row == null) {
            return Optional.empty();
        }
        named.update(MARK_PROCESSING_SQL, new MapSqlParameterSource()
                .addValue("id", row.mergeId()).addValue("token", row.leaseToken())
                .addValue("leaseSeconds", leaseSeconds).addValue("node", node));
        return Optional.of(new ClaimedMerge(row.mergeId(), row.clientId(), row.documentGroupId(),
                row.outputFilename(), row.externalRef(), row.attempts(), row.correlationId(), row.leaseToken(),
                documentIds(row.mergeId())));
    }

    /** @return false if this worker no longer holds the lease (another worker took the row over). */
    public boolean markCompleted(ClaimedMerge c, String outputDocumentId, int pageCount) {
        return named.update(COMPLETE_SQL, new MapSqlParameterSource()
                .addValue("id", c.mergeId()).addValue("token", c.leaseToken())
                .addValue("docId", outputDocumentId).addValue("pages", pageCount)) == 1;
    }

    public boolean markError(ClaimedMerge c, String errorCode, String error, long retryInSeconds) {
        return named.update(ERROR_SQL, new MapSqlParameterSource()
                .addValue("id", c.mergeId()).addValue("token", c.leaseToken())
                .addValue("code", errorCode).addValue("error", truncate(error))
                .addValue("delaySeconds", retryInSeconds)) == 1;
    }

    public boolean markFailed(ClaimedMerge c, String errorCode, String error) {
        return named.update(FAIL_SQL, new MapSqlParameterSource()
                .addValue("id", c.mergeId()).addValue("token", c.leaseToken())
                .addValue("code", errorCode).addValue("error", truncate(error))) == 1;
    }

    // ---------------------------------------------------------------- helpers

    private MergeRequest mapMergeRequest(ResultSet rs, int rowNum) throws SQLException {
        String id = rs.getString("merge_id");
        int pages = rs.getInt("page_count");
        Integer pageCount = rs.wasNull() ? null : pages;
        return new MergeRequest(id,
                rs.getString("client_id"),
                rs.getString("document_group_id"),
                rs.getString("output_filename"),
                rs.getString("external_ref"),
                MergeStatus.valueOf(rs.getString("status")),
                rs.getInt("attempts"),
                rs.getInt("source_count"),
                pageCount,
                rs.getString("output_document_id"),
                rs.getString("error_code"),
                rs.getString("last_error"),
                instant(rs, "next_attempt_at"),
                instant(rs, "created_at"),
                instant(rs, "started_at"),
                instant(rs, "completed_at"),
                documentIds(id));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    private static void requireTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Merge request SQL must run inside a transaction");
        }
    }

    private static String truncate(String s) {
        return s == null || s.length() <= 1000 ? s : s.substring(0, 1000);
    }
}
