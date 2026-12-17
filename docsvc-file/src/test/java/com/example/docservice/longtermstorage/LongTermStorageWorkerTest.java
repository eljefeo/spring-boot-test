package com.example.docservice.longtermstorage;

import com.example.docservice.TestProperties;
import com.example.docservice.file.service.DocumentStorageService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.transaction.PlatformTransactionManager;

import java.nio.file.Files;
import java.nio.file.Path;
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

class LongTermStorageWorkerTest {

    @TempDir
    Path nas;

    private LongTermStorageQueueRepository queue;
    private LongTermStorageGateway gateway;
    private LongTermStorageWorker worker;

    @BeforeEach
    void setUp() throws Exception {
        queue = mock(LongTermStorageQueueRepository.class);
        gateway = mock(LongTermStorageGateway.class);
        DocumentStorageService storage = new DocumentStorageService(TestProperties.fileService(nas));
        worker = new LongTermStorageWorker(queue, gateway, storage, TestProperties.longTermStorage(),
                mock(PlatformTransactionManager.class));
        Files.createDirectories(nas.resolve("acme"));
        Files.writeString(nas.resolve("acme/doc-1.pdf"), "%PDF-1.7");
    }

    @AfterEach
    void tearDown() throws Exception {
        worker.shutdown();
    }

    private static ClaimedLongTermStorage row(String filePath, int attempts) {
        return new ClaimedLongTermStorage(7L, "doc-1", "acme", attempts, "retention", "corr-1",
                "a.pdf", filePath, 8, "abc", "UPLOAD", null);
    }

    @Test
    void successStoresArchiveReference() {
        when(queue.claimNext()).thenReturn(Optional.of(row("acme/doc-1.pdf", 0)));
        when(gateway.archive(any(), any())).thenReturn("ARC-123");

        assertThat(worker.processOne()).isTrue();

        verify(queue).markCompleted(eq(7L), anyString(), eq("ARC-123"));
    }

    @Test
    void missingFileIsRetriedWithoutCallingArchive() {
        when(queue.claimNext()).thenReturn(Optional.of(row("acme/missing.pdf", 0)));

        worker.processOne();

        verify(gateway, never()).archive(any(), any());
        verify(queue).scheduleRetry(eq(7L), anyString(), anyString(), eq(30L));
    }

    @Test
    void lastAttemptMarksFailed() {
        when(queue.claimNext()).thenReturn(Optional.of(row("acme/doc-1.pdf", 2)));
        when(gateway.archive(any(), any())).thenThrow(new RuntimeException("archive down"));

        worker.processOne();

        verify(queue).markFailed(eq(7L), anyString(), anyString());
        verify(queue, never()).scheduleRetry(anyLong(), anyString(), anyString(), anyLong());
    }
}
