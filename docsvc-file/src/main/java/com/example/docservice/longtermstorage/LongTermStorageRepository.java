package com.example.docservice.longtermstorage;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** JPA access for creating long-term storage requests and showing their status. Claiming is in LongTermStorageQueueRepository. */
public interface LongTermStorageRepository extends JpaRepository<LongTermStorageRequest, Long> {

    List<LongTermStorageRequest> findByDocumentIdOrderByLongTermStorageIdDesc(String documentId);

    Optional<LongTermStorageRequest> findFirstByDocumentIdAndStatusInOrderByLongTermStorageIdDesc(String documentId,
                                                                             Collection<LongTermStorageStatus> statuses);
}
