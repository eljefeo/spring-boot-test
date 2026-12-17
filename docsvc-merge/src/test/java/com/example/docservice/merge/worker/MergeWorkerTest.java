package com.example.docservice.merge.worker;

import com.example.docservice.merge.TestMergeProperties;
import com.example.docservice.merge.client.FileServiceDocument;
import com.example.docservice.merge.domain.ClaimedMerge;
import com.example.docservice.merge.repository.MergeRequestRepository;
import com.example.docservice.merge.service.MergeEngine;
import com.example.docservice.common.NotFoundException;
import com.example.docservice.common.UpstreamException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Outcome rules: COMPLETED, FAILED (permanent or out of attempts), ERROR (retry later). maxAttempts = 3. */
class MergeWorkerTest {

    private MergeRequestRepository repo;
    private MergeEngine engine;
    private MergeWorker worker;

    @BeforeEach
    void setUp() {
        repo = mock(MergeRequestRepository.class);
        engine = mock(MergeEngine.class);
        PlatformTransactionManager tx = mock(PlatformTransactionManager.class);
        when(tx.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        worker = new MergeWorker(repo, engine, TestMergeProperties.with(Path.of("/tmp"), 1_000_000L), tx);
        when(repo.markCompleted(any(), anyString(), org.mockito.ArgumentMatchers.anyInt())).thenReturn(true);
        when(repo.markError(any(), anyString(), anyString(), anyLong())).thenReturn(true);
        when(repo.markFailed(any(), anyString(), anyString())).thenReturn(true);
    }

    @AfterEach
    void tearDown() throws Exception {
        worker.shutdown();
    }

    private ClaimedMerge claimed(int attempt) {
        ClaimedMerge c = new ClaimedMerge("c-1", "acme", "g1", "pack.pdf", null, attempt, "corr",
                "token", List.of("a", "b"));
        when(repo.claimNext(anyLong(), anyString())).thenReturn(Optional.of(c));
        return c;
    }

    @Test
    void nothingToClaim() {
        when(repo.claimNext(anyLong(), anyString())).thenReturn(Optional.empty());
        assertThat(worker.processOne()).isFalse();
    }

    @Test
    void successIsCompletedWithTheFileServiceDocumentId() {
        ClaimedMerge c = claimed(1);
        when(engine.run(c)).thenReturn(new MergeEngine.Result(new FileServiceDocument("doc-9", "g1", "acme",
                "pack.pdf", "application/pdf", 10, "sha", "MERGED", null, "docsvc-merge", Instant.now()), 7));

        assertThat(worker.processOne()).isTrue();
        verify(repo).markCompleted(c, "doc-9", 7);
    }

    @Test
    void noAccessIsAPermanentFailure() {
        ClaimedMerge c = claimed(1);
        when(engine.run(c)).thenThrow(new NotFoundException("Documents not found: [b]"));

        worker.processOne();

        verify(repo).markFailed(eq(c), eq("DOCUMENT_NOT_ACCESSIBLE"), anyString());
        verify(repo, never()).markError(any(), anyString(), anyString(), anyLong());
    }

    @Test
    void fileServiceDownIsATemporaryErrorWithBackoff() {
        ClaimedMerge c = claimed(2);
        when(engine.run(c)).thenThrow(new UpstreamException("File service unavailable"));

        worker.processOne();

        verify(repo).markError(eq(c), eq("UPSTREAM_ERROR"), anyString(), eq(120L));   // 60s * 2^(2-1)
    }

    @Test
    void temporaryErrorOnTheLastAttemptBecomesFailed() {
        ClaimedMerge c = claimed(3);
        when(engine.run(c)).thenThrow(new UpstreamException("File service unavailable"));

        worker.processOne();

        verify(repo).markFailed(eq(c), eq("UPSTREAM_ERROR"), anyString());
    }

    @Test
    void rowThatKeepsComingBackIsFailedWithoutWorking() {
        ClaimedMerge c = claimed(4);   // > maxAttempts, e.g. leases kept expiring

        worker.processOne();

        verify(engine, never()).run(any());
        verify(repo).markFailed(eq(c), eq("TOO_MANY_ATTEMPTS"), anyString());
    }
}
