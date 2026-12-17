package com.example.docservice.file.repository;

import com.example.docservice.file.domain.Document;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.Optional;

public interface DocumentRepository extends JpaRepository<Document, String> {

    Page<Document> findByDocumentGroupIdIn(Collection<String> documentGroupIds, Pageable pageable);

    Optional<Document> findByClientIdAndIdempotencyKey(String clientId, String idempotencyKey);
}
