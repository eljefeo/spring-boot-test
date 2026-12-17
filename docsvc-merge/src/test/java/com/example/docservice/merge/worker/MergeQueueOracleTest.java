package com.example.docservice.merge.worker;

import com.example.docservice.merge.domain.ClaimedMerge;
import com.example.docservice.merge.domain.MergeRequest;
import com.example.docservice.merge.domain.MergeStatus;
import com.example.docservice.merge.repository.MergeRequestRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.oracle.OracleContainer;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Proves the merge claim rules against a real Oracle (Docker required; skipped without it):
 * two servers never claim the same row, a PROCESSING row is left alone until its lease expires, and a
 * worker that lost its lease can't overwrite the new owner's result.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "merge.worker.enabled=false",
        "spring.sql.init.mode=always",
        "spring.sql.init.schema-locations=classpath:db/schema-merge-service-oracle.sql",
        "docservice.security.require-client-certificate=false",
        "logging.file.name=target/test-logs/merge-service.json",
        "DOCSVC_MERGE_CLIENT_SECRET=test-secret"
})
class MergeQueueOracleTest {

    @Container
    static OracleContainer oracle = new OracleContainer("gvenzl/oracle-free:23-slim-faststart");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", oracle::getJdbcUrl);
        r.add("spring.datasource.username", oracle::getUsername);
        r.add("spring.datasource.password", oracle::getPassword);
    }

    @Autowired
    MergeRequestRepository repo;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    PlatformTransactionManager txManager;

    private TransactionTemplate newTx() {
        TransactionTemplate t = new TransactionTemplate(txManager);
        t.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return t;
    }

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM merge_request_document");
        jdbc.update("DELETE FROM merge_request");
        newTx().executeWithoutResult(s -> {
            repo.insert("c1", "acme", "g1", "one.pdf", null, null, null, List.of("a", "b", "a"));
            repo.insert("c2", "acme", "g1", "two.pdf", null, null, null, List.of("c"));
        });
    }

    @Test
    void sourcesKeepTheirOrderIncludingRepeats() {
        assertThat(repo.documentIds("c1")).containsExactly("a", "b", "a");
    }

    @Test
    void twoServersClaimDifferentRowsAndProcessingRowsAreLeftAlone() {
        Optional<ClaimedMerge> a = newTx().execute(s -> repo.claimNext(1800, "server1"));
        Optional<ClaimedMerge> b = newTx().execute(s -> repo.claimNext(1800, "server2"));
        Optional<ClaimedMerge> none = newTx().execute(s -> repo.claimNext(1800, "server1"));

        assertThat(a).isPresent();
        assertThat(b).isPresent();
        assertThat(a.get().mergeId()).isNotEqualTo(b.get().mergeId());
        assertThat(none).as("both rows are PROCESSING with a live lease").isEmpty();
        assertThat(repo.findById(a.get().mergeId()).orElseThrow().status()).isEqualTo(MergeStatus.PROCESSING);
    }

    @Test
    void expiredLeaseIsTakenOverAndTheOldOwnerCannotWriteItsResult() {
        ClaimedMerge first = newTx().execute(s -> repo.claimNext(1800, "server1")).orElseThrow();
        // simulate server1 dying: its lease has run out
        jdbc.update("UPDATE merge_request SET lease_expires_at = SYSTIMESTAMP - INTERVAL '1' MINUTE WHERE merge_id = ?",
                first.mergeId());

        ClaimedMerge takeover = newTx().execute(s -> repo.claimNext(1800, "server2")).orElseThrow();
        assertThat(takeover.mergeId()).isEqualTo(first.mergeId());
        assertThat(takeover.attempts()).isEqualTo(2);

        Boolean oldOwnerWrote = newTx().execute(s -> repo.markCompleted(first, "doc-old", 1));
        Boolean newOwnerWrote = newTx().execute(s -> repo.markCompleted(takeover, "doc-new", 3));

        assertThat(oldOwnerWrote).isFalse();
        assertThat(newOwnerWrote).isTrue();
        MergeRequest done = repo.findById(first.mergeId()).orElseThrow();
        assertThat(done.status()).isEqualTo(MergeStatus.COMPLETED);
        assertThat(done.outputDocumentId()).isEqualTo("doc-new");
    }

    @Test
    void errorRowWaitsForItsRetryTime() {
        ClaimedMerge c = newTx().execute(s -> repo.claimNext(1800, "server1")).orElseThrow();
        newTx().executeWithoutResult(s -> repo.markError(c, "UPSTREAM_ERROR", "file service down", 3600));

        Optional<ClaimedMerge> next = newTx().execute(s -> repo.claimNext(1800, "server1"));
        assertThat(next).isPresent();
        assertThat(next.get().mergeId()).as("the ERROR row isn't due for an hour").isNotEqualTo(c.mergeId());
    }
}
