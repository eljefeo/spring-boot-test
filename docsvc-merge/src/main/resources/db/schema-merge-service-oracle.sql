-- =====================================================================
-- merge-service schema (Oracle 19c+). Run once by the DBA / migration tool.
-- Used ONLY by merge-service.war, ideally as its own schema/user (e.g.
-- DOCSVC_MERGE) in the same database as the file service. The merge WAR
-- never reads file service tables: it checks documents through the file service API.
-- Timestamps are TIMESTAMP WITH TIME ZONE compared against SYSTIMESTAMP, so
-- app server clocks never matter for retries and leases.
-- =====================================================================

CREATE TABLE merge_request (
    merge_id       VARCHAR2(36)        NOT NULL,   -- UUID, returned to the client
    client_id          VARCHAR2(64)        NOT NULL,   -- requesting client; only it can see this row
    document_group_id  VARCHAR2(64)        NOT NULL,   -- all sources must be in this group; output goes here
    output_filename    VARCHAR2(255 CHAR)  NOT NULL,
    external_ref       VARCHAR2(255 CHAR),
    idempotency_key    VARCHAR2(80),                   -- client's Idempotency-Key, if sent
    -- PENDING    accepted, waiting for the worker
    -- PROCESSING claimed by a worker (lease_expires_at says until when)
    -- COMPLETED  merged and stored by the file service (output_document_id)
    -- ERROR      temporary failure (file service/Apigee down...), retried at next_attempt_at
    -- FAILED     permanent failure (no access, unreadable PDF...) or out of attempts
    status             VARCHAR2(20)        NOT NULL,
    attempts           NUMBER(5)           DEFAULT 0 NOT NULL,
    next_attempt_at    TIMESTAMP(6) WITH TIME ZONE DEFAULT SYSTIMESTAMP NOT NULL,
    lease_token        VARCHAR2(36),                   -- which claim owns the PROCESSING row
    lease_expires_at   TIMESTAMP(6) WITH TIME ZONE,    -- after this, another worker may take over
    source_count       NUMBER(10)          NOT NULL,
    page_count         NUMBER(10),
    output_document_id VARCHAR2(36),                   -- DOCUMENT_ID assigned by the file service
    error_code         VARCHAR2(50),                   -- DOCUMENT_NOT_ACCESSIBLE, UNREADABLE_PDF, UPSTREAM_ERROR, ...
    last_error         VARCHAR2(2000),
    correlation_id     VARCHAR2(64),
    processed_by       VARCHAR2(100),
    created_at         TIMESTAMP(6) WITH TIME ZONE DEFAULT SYSTIMESTAMP NOT NULL,
    updated_at         TIMESTAMP(6) WITH TIME ZONE DEFAULT SYSTIMESTAMP NOT NULL,
    started_at         TIMESTAMP(6) WITH TIME ZONE,
    completed_at       TIMESTAMP(6) WITH TIME ZONE,
    CONSTRAINT pk_merge_request PRIMARY KEY (merge_id),
    CONSTRAINT ck_merge_request_status CHECK (status IN ('PENDING', 'PROCESSING', 'COMPLETED', 'ERROR', 'FAILED'))
);

-- Source documents in merge order (seq 1..n). The same document may appear more than once.
CREATE TABLE merge_request_document (
    merge_id   VARCHAR2(36)  NOT NULL,
    seq            NUMBER(5)     NOT NULL,
    document_id    VARCHAR2(36)  NOT NULL,
    CONSTRAINT pk_merge_request_document PRIMARY KEY (merge_id, seq),
    CONSTRAINT fk_merge_request_document FOREIGN KEY (merge_id) REFERENCES merge_request (merge_id)
);

-- Worker claim query: due PENDING/ERROR rows, and PROCESSING rows whose lease ran out.
CREATE INDEX ix_merge_request_due   ON merge_request (status, next_attempt_at);
CREATE INDEX ix_merge_request_lease ON merge_request (status, lease_expires_at);
CREATE INDEX ix_merge_request_client ON merge_request (client_id, created_at);

-- One merge per (client, Idempotency-Key); rows without a key are not indexed.
CREATE UNIQUE INDEX ux_merge_request_idempotency ON merge_request (
    CASE WHEN idempotency_key IS NOT NULL THEN client_id END,
    CASE WHEN idempotency_key IS NOT NULL THEN idempotency_key END
);

-- Ops helpers ----------------------------------------------------------
-- Status overview:
--   SELECT status, COUNT(*) FROM merge_request GROUP BY status;
-- Re-drive a FAILED merge (e.g. after fixing a group grant):
--   UPDATE merge_request SET status = 'PENDING', attempts = 0, next_attempt_at = SYSTIMESTAMP,
--          error_code = NULL, last_error = NULL, updated_at = SYSTIMESTAMP WHERE merge_id = :id;
-- Purge old finished rows (schedule monthly):
--   DELETE FROM merge_request_document WHERE merge_id IN (SELECT merge_id FROM merge_request
--          WHERE status IN ('COMPLETED','FAILED') AND completed_at < SYSTIMESTAMP - INTERVAL '90' DAY);
--   DELETE FROM merge_request WHERE status IN ('COMPLETED','FAILED') AND completed_at < SYSTIMESTAMP - INTERVAL '90' DAY;
