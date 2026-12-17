package com.example.docservice.file.feedback;

import com.example.docservice.TestProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

import java.nio.file.Path;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FeedbackWorkerTest {

    private FeedbackEventRepository repo;
    private FeedbackClient client;
    private FeedbackWorker worker;

    @BeforeEach
    void setUp() {
        repo = mock(FeedbackEventRepository.class);
        client = mock(FeedbackClient.class);
        worker = new FeedbackWorker(repo, client, TestProperties.feedback(),
                mock(PlatformTransactionManager.class));
    }

    @AfterEach
    void tearDown() throws Exception {
        worker.shutdown();
    }

    private static ClaimedEvent event(String clientId, int attempts) {
        return new ClaimedEvent(42L, "doc-1", clientId, "DOCUMENT_STORED", attempts, "a.pdf", 10, "abc", null, "corr-1");
    }

    @Test
    void nothingToClaim() {
        when(repo.claimNext()).thenReturn(Optional.empty());
        assertThat(worker.processOne()).isFalse();
    }

    @Test
    void successMarksComplete() {
        when(repo.claimNext()).thenReturn(Optional.of(event("acme", 0)));
        assertThat(worker.processOne()).isTrue();
        verify(repo).markComplete(eq(42L), anyString());
    }

    @Test
    void failureSchedulesRetryWithBackoff() {
        when(repo.claimNext()).thenReturn(Optional.of(event("acme", 1)));
        doThrow(new RuntimeException("connection refused")).when(client).send(any(), any());

        worker.processOne();

        verify(repo).scheduleRetry(eq(42L), anyString(), anyString(), eq(60L)); // 30s * 2^(2-1)
        verify(repo, never()).markComplete(eq(42L), anyString());
    }

    @Test
    void lastAttemptMarksFailed() {
        when(repo.claimNext()).thenReturn(Optional.of(event("acme", 2))); // 3rd attempt == maxAttempts
        doThrow(new RuntimeException("boom")).when(client).send(any(), any());

        worker.processOne();

        verify(repo).markFailed(eq(42L), anyString(), anyString());
    }

    @Test
    void unknownClientIsRetriedNotCalled() {
        when(repo.claimNext()).thenReturn(Optional.of(event("nobody", 0)));
        worker.processOne();
        verify(client, never()).send(any(), any());
        verify(repo).scheduleRetry(eq(42L), anyString(), anyString(), eq(30L));
    }

    @Test
    void backoffIsCapped() {
        var settings = TestProperties.worker();
        assertThat(settings.backoffSeconds(1)).isEqualTo(30);
        assertThat(settings.backoffSeconds(4)).isEqualTo(240);
        assertThat(settings.backoffSeconds(10)).isEqualTo(300);
    }
}
