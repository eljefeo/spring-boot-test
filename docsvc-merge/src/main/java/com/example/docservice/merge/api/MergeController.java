package com.example.docservice.merge.api;

import com.example.docservice.merge.client.FileApiClient;
import com.example.docservice.merge.domain.MergeRequest;
import com.example.docservice.merge.service.MergeRequestService;
import com.example.docservice.merge.service.MergeRequestService.NewMerge;
import com.example.docservice.common.BadRequestException;
import com.example.docservice.common.logging.Actions;
import com.example.docservice.common.logging.LogFields;
import com.example.docservice.config.MergeServiceProperties;
import com.example.docservice.security.ClientContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.time.Instant;
import java.util.List;

/**
 * Merge API (merge-service.war).
 *
 *   POST /merge/v1/merges        { documentGroupId, documentIds: [...], outputFilename?, externalRef? }
 *                                        header Idempotency-Key? -> 202 Accepted (new) or 200 (repeat of the key)
 *   GET  /merge/v1/merges/{id}   status: PENDING | PROCESSING | COMPLETED | ERROR | FAILED
 *
 * The POST only checks access and records the request; the merge worker does the merge. When the
 * merged document is stored, the client gets the normal DOCUMENT_STORED callback from the file service, and
 * the status here shows COMPLETED with the new outputDocumentId.
 */
@RestController
@RequestMapping("/merge/v1/merges")
public class MergeController {

    private static final Logger log = LoggerFactory.getLogger(MergeController.class);

    public record MergeResponse(
            String mergeId,
            String status,
            String documentGroupId,
            List<String> documentIds,
            String outputFilename,
            String externalRef,
            int attempts,
            Integer pageCount,
            String outputDocumentId,
            URI outputDocumentUrl,
            String errorCode,
            String error,
            Instant nextAttemptAt,
            Instant createdAt,
            Instant startedAt,
            Instant completedAt) {
    }

    private final MergeRequestService service;
    private final FileApiClient fileApi;
    private final MergeServiceProperties props;
    private final ClientContext clients;

    public MergeController(MergeRequestService service, FileApiClient fileApi, MergeServiceProperties props,
                               ClientContext clients) {
        this.service = service;
        this.fileApi = fileApi;
        this.props = props;
        this.clients = clients;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<MergeResponse> submit(@Valid @RequestBody SubmitMergeRequest body,
                                                    @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
                                                    HttpServletRequest request) {
        String clientId = clients.requireClientId(request);
        if (idempotencyKey != null && (idempotencyKey.isBlank() || idempotencyKey.length() > 80)) {
            throw new BadRequestException("Idempotency-Key must be 1-80 characters");
        }
        MergeRequestService.SubmitResult result = service.submit(clientId,
                new NewMerge(body.documentGroupId().trim(), body.documentIds(), body.outputFilename(),
                        body.externalRef()), idempotencyKey);
        MergeRequest c = result.mergeRequest();
        return ResponseEntity.status(result.created() ? HttpStatus.ACCEPTED : HttpStatus.OK)
                .location(statusUri(c.mergeId()))
                .body(toResponse(c));
    }

    @GetMapping("/{mergeId}")
    public MergeResponse status(@PathVariable String mergeId, HttpServletRequest request) {
        MergeRequest c = service.get(clients.requireClientId(request), mergeId);
        Actions.info(log, Actions.MERGE_REQUEST, "success", "Merge status returned",
                LogFields.MERGE_ID, mergeId, "status", c.status());
        return toResponse(c);
    }

    private MergeResponse toResponse(MergeRequest c) {
        return new MergeResponse(c.mergeId(), c.status().name(), c.documentGroupId(), c.documentIds(),
                c.outputFilename(), c.externalRef(), c.attempts(), c.pageCount(), c.outputDocumentId(),
                c.outputDocumentId() != null ? fileApi.documentUri(c.outputDocumentId()) : null,
                c.errorCode(), c.lastError(), c.nextAttemptAt(), c.createdAt(), c.startedAt(), c.completedAt());
    }

    private URI statusUri(String mergeId) {
        return URI.create(props.publicBaseUrl().toString().replaceAll("/+$", "")
                + "/merge/v1/merges/" + mergeId);
    }
}
