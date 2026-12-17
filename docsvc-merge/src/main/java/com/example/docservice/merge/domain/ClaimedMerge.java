package com.example.docservice.merge.domain;

import java.util.List;

/**
 * A merge this worker has claimed (status PROCESSING). {@code leaseToken} proves the claim: the
 * final update only applies if the row still carries this token, so a worker whose lease ran out
 * (and whose row another worker took over) can't overwrite the newer result.
 *
 * @param attempts attempts INCLUDING this one
 */
public record ClaimedMerge(
        String mergeId,
        String clientId,
        String documentGroupId,
        String outputFilename,
        String externalRef,
        int attempts,
        String correlationId,
        String leaseToken,
        List<String> documentIds) {
}
