package com.example.docservice.file.feedback;

import com.example.docservice.longtermstorage.LongTermStorageQueueRepository;
import com.example.docservice.longtermstorage.ClaimedLongTermStorage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.oracle.OracleContainer;

import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Proves the two-server locking against a real Oracle (Docker required; skipped without it).
 * Two transactions on separate connections play "server A" and "server B".
 *
 *   mvn test -Dtest=OracleSkipLockedTest
 *
 * Note: a transaction that already holds a row lock gets that same row back from a second
 * claimNext() (Oracle only skips rows locked by OTHER sessions), which is why each "server" below
 * is its own REQUIRES_NEW transaction on its own connection, and why the worker claims once per tx.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "feedback.worker.enabled=false",
        "long-term-storage.worker.enabled=false",
        "logging.file.name=target/test-logs/file-service.json",
        "DOCSVC_FILE_DB_PASSWORD=unused",
        "spring.sql.init.mode=always",
        "spring.sql.init.schema-locations=classpath:db/schema-file-service-oracle.sql",
        "docservice.security.require-client-certificate=false"
})
class OracleSkipLockedTest {

    @Container
    static OracleContainer oracle = new OracleContainer("gvenzl/oracle-free:23-slim-faststart");

    @TempDir
    static Path nas;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", oracle::getJdbcUrl);
        r.add("spring.datasource.username", oracle::getUsername);
        r.add("spring.datasource.password", oracle::getPassword);
        r.add("file.storage.base-path", () -> nas.toString());
    }

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    FeedbackEventRepository events;
    @Autowired
    PlatformTransactionManager txManager;
    @Autowired
    LongTermStorageQueueRepository ltsQueue;

    private TransactionTemplate newTx() {
        TransactionTemplate t = new TransactionTemplate(txManager);
        t.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return t;
    }

    @BeforeEach
    void seed() {
        jdbc.update("DELETE FROM long_term_storage");
        jdbc.update("DELETE FROM document_events");
        jdbc.update("DELETE FROM document");
        jdbc.update("DELETE FROM client_document_group");
        jdbc.update("DELETE FROM document_group");
        jdbc.update("INSERT INTO document_group (document_group_id, name) VALUES ('g1', 'test group')");
        jdbc.update("INSERT INTO client_document_group (client_id, document_group_id) VALUES ('acme', 'g1')");
        jdbc.update("""
                INSERT INTO document (document_id, document_group_id, client_id, file_name, file_path, file_size, sha256, source_type)
                VALUES ('d1', 'g1', 'acme', 'a.pdf', 'acme/a.pdf', 1, 'x', 'UPLOAD')""");
        for (int i = 0; i < 3; i++) {
            jdbc.update("""
                    INSERT INTO document_events (document_id, client_id, event_type, status)
                    VALUES ('d1', 'acme', 'DOCUMENT_STORED', 'PENDING')""");
        }
    }

    @Test
    void secondServerSkipsTheRowTheFirstServerHolds() throws Exception {
        CountDownLatch aHasLock = new CountDownLatch(1);
        CountDownLatch bFinished = new CountDownLatch(1);

        // Server A: claim one event and keep the transaction (and lock) open until B is done.
        CompletableFuture<Long> serverA = CompletableFuture.supplyAsync(() -> newTx().execute(s -> {
            long id = events.claimNext().orElseThrow().eventId();
            aHasLock.countDown();
            await(bFinished);
            s.setRollbackOnly();
            return id;
        }));

        assertThat(aHasLock.await(30, TimeUnit.SECONDS)).isTrue();

        // Servers B, C, D: each its own transaction/connection, opened while A (and each other) hold locks.
        long[] claims = newTx().execute(b -> {
            long bId = events.claimNext().orElseThrow().eventId();          // skips A's row, no waiting
            long cId = newTx().execute(c -> {
                long id = events.claimNext().orElseThrow().eventId();       // skips A's and B's rows
                Optional<ClaimedEvent> d = newTx().execute(dTx -> events.claimNext());
                assertThat(d).as("all three rows are locked by A, B and C").isEmpty();
                c.setRollbackOnly();
                return id;
            });
            b.setRollbackOnly();
            return new long[]{bId, cId};
        });
        bFinished.countDown();

        long aClaim = serverA.get(30, TimeUnit.SECONDS);
        assertThat(claims).doesNotContain(aClaim);
        assertThat(claims[0]).isNotEqualTo(claims[1]);
    }

    @Test
    void retryIsNotClaimableUntilDue() {
        Long retried = newTx().execute(s -> {
            ClaimedEvent e = events.claimNext().orElseThrow();
            events.scheduleRetry(e.eventId(), "test", "HTTP 503", 3600);
            return e.eventId();
        });
        for (int i = 0; i < 2; i++) {   // the two other events are still due
            newTx().executeWithoutResult(s -> {
                ClaimedEvent e = events.claimNext().orElseThrow();
                assertThat(e.eventId()).isNotEqualTo(retried);
                events.markComplete(e.eventId(), "test");
            });
        }
        Optional<ClaimedEvent> none = newTx().execute(s -> events.claimNext());
        assertThat(none).as("retried event is not due for an hour").isEmpty();
    }

    @Test
    void longTermStorageRowsAreClaimedWithTheSameSkipLockedRules() throws Exception {
        jdbc.update("INSERT INTO long_term_storage (document_id, client_id, status) VALUES ('d1', 'acme', 'PENDING')");
        jdbc.update("""
                INSERT INTO document (document_id, document_group_id, client_id, file_name, file_path, file_size, sha256, source_type)
                VALUES ('d2', 'g1', 'acme', 'b.pdf', 'acme/b.pdf', 1, 'y', 'UPLOAD')""");
        jdbc.update("INSERT INTO long_term_storage (document_id, client_id, status) VALUES ('d2', 'acme', 'PENDING')");

        newTx().executeWithoutResult(a -> {
            ClaimedLongTermStorage first = ltsQueue.claimNext().orElseThrow();
            ClaimedLongTermStorage second = newTx().execute(b -> ltsQueue.claimNext().orElseThrow());
            assertThat(second.longTermStorageId()).isNotEqualTo(first.longTermStorageId());
            assertThat(first.filePath()).isNotBlank();
            a.setRollbackOnly();
        });
    }

    @Test
    void onlyOneActiveLongTermStoragePerDocument() {
        jdbc.update("INSERT INTO long_term_storage (document_id, client_id, status) VALUES ('d1', 'acme', 'PENDING')");
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO long_term_storage (document_id, client_id, status) VALUES ('d1', 'acme', 'PENDING')"))
                .isInstanceOf(DataIntegrityViolationException.class);
        // a FAILED one does not block a new request
        jdbc.update("UPDATE long_term_storage SET status = 'FAILED' WHERE document_id = 'd1'");
        jdbc.update("INSERT INTO long_term_storage (document_id, client_id, status) VALUES ('d1', 'acme', 'PENDING')");
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
