package com.example.docservice.file.service;

import com.example.docservice.TestProperties;
import com.example.docservice.file.access.DocumentAccessService;
import com.example.docservice.file.domain.Document;
import com.example.docservice.file.domain.SourceType;
import com.example.docservice.file.repository.DocumentEventRepository;
import com.example.docservice.file.repository.DocumentRepository;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** A repeat upload with the same Idempotency-Key must not store a second file or queue a second callback. */
class FileServiceIdempotencyTest {

    @Test
    void repeatKeyReturnsTheFirstDocumentWithoutStoringAgain() {
        DocumentStorageService storage = mock(DocumentStorageService.class);
        DocumentRepository documents = mock(DocumentRepository.class);
        DocumentEventRepository events = mock(DocumentEventRepository.class);
        TransactionTemplate tx = mock(TransactionTemplate.class);
        FileService fileService = new FileService(storage, documents, events, tx,
                TestProperties.fileService(Path.of("/tmp")), TestProperties.feedback(), mock(ApplicationEventPublisher.class),
                mock(DocumentAccessService.class));

        Document first = new Document("doc-1", "acme-statements", "acme", "pack.pdf", "acme/2026/12/15/doc-1.pdf", "application/pdf",
                10, "abc", SourceType.MERGED, null, Instant.now(), "node1", "merge:k1", "docsvc-merge");
        when(documents.findByClientIdAndIdempotencyKey("acme", "merge:k1")).thenReturn(Optional.of(first));

        FileService.RegisterResult result = fileService.registerDocument(
                new FileService.NewDocument("acme-statements", "acme", "docsvc-merge", "pack.pdf",
                        SourceType.MERGED, null, "merge:k1"),
                new ByteArrayInputStream("%PDF-1.7".getBytes()));

        assertThat(result.created()).isFalse();
        assertThat(result.document().getDocumentId()).isEqualTo("doc-1");
        verify(storage, never()).store(any(), any(), any());
        verify(events, never()).save(any());
    }
}
