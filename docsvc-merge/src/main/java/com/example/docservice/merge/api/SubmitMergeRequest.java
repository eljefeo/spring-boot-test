package com.example.docservice.merge.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * Body of POST /merge/v1/merges.
 * <pre>
 * { "documentGroupId": "acme-statements",
 *   "documentIds": ["9f1c...", "3ab2...", "9f1c..."],
 *   "outputFilename": "statement-pack.pdf",
 *   "externalRef": "ORDER-123" }
 * </pre>
 * Documents are merged in the order listed (repeats allowed). All must be in documentGroupId, which the
 * client must have access to; the merged document is stored in the same group.
 */
public record SubmitMergeRequest(
        @NotBlank @Size(max = 64) String documentGroupId,
        @NotEmpty List<@NotBlank @Size(max = 36) String> documentIds,
        @Size(max = 255) String outputFilename,
        @Size(max = 255) String externalRef) {
}
