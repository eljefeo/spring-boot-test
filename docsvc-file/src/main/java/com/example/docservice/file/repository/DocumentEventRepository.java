package com.example.docservice.file.repository;

import com.example.docservice.file.domain.DocumentEvent;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/** JPA access for inserting events and showing their status. Claiming is done in FeedbackEventRepository. */
public interface DocumentEventRepository extends JpaRepository<DocumentEvent, Long> {

    List<DocumentEvent> findByDocumentIdOrderByEventIdAsc(String documentId);
}
