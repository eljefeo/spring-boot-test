package com.example.docservice.merge.client;

import com.example.docservice.common.BadRequestException;
import com.example.docservice.common.ForbiddenException;
import com.example.docservice.common.NotFoundException;
import com.example.docservice.common.UpstreamException;
import com.example.docservice.common.OutboundHttp;
import com.example.docservice.common.logging.Actions;
import com.example.docservice.common.logging.LogFields;
import com.example.docservice.common.logging.RequestLoggingFilter;
import com.example.docservice.config.MergeServiceProperties;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The merge service's only way to reach documents: the file service API, through Apigee.
 *
 * Every call carries
 *   Authorization: Bearer <merge's own Apigee token>
 *   X-On-Behalf-Of: <end client>     -> file service enforces that client's ownership and stores the result
 *                                       under that client (allowed only because merge's Apigee app
 *                                       is in the file service's trusted-service-client-ids)
 *   X-Correlation-Id                 -> one id across merge, file service and the eventual callback
 *
 * Error mapping: file service 404 -> NotFound, 400/413/422 -> BadRequest (with its message), 403 on upload
 * -> Forbidden, anything else (401 after a token refresh, other 403, 5xx, network) -> Upstream (502 /
 * retried by the worker).
 */
@Component
public class FileApiClient {

    private static final Logger log = LoggerFactory.getLogger(FileApiClient.class);
    public static final String ON_BEHALF_OF = "X-On-Behalf-Of";

    private final RestClient restClient;
    private final ApigeeTokenProvider tokens;
    private final MergeServiceProperties.FileApi api;

    public FileApiClient(MergeServiceProperties props, ApigeeTokenProvider tokens, RestClient.Builder builder) {
        this.api = props.fileApi();
        this.tokens = tokens;
        this.restClient = builder
                .baseUrl(api.baseUrl().toString())
                .requestFactory(OutboundHttp.requestFactory(api.connectTimeout(), api.readTimeout(), api.tls()))
                .build();
    }

    /** File service's answer to POST /file/v1/documents/lookup. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record LookupResult(List<FileServiceDocument> documents, List<String> notFound) {
    }

    /**
     * Metadata of many documents in one call. The file service returns only documents that exist AND that
     * {@code clientId} can access through its document-group grants; all others are in notFound.
     */
    public LookupResult lookup(String clientId, List<String> documentIds) {
        return call("lookupDocuments", null, () -> restClient.post()
                .uri("/file/v1/documents/lookup")
                .contentType(MediaType.APPLICATION_JSON)
                .headers(h -> headers(h, clientId))
                .body(Map.of("documentIds", documentIds))
                .retrieve()
                .body(LookupResult.class));
    }

    /** Metadata of one document; 404 if it doesn't exist or the client has no access to its group. */
    public FileServiceDocument getDocument(String clientId, String documentId) {
        return call("getDocument", documentId, () -> restClient.get()
                .uri("/file/v1/documents/{id}", documentId)
                .headers(h -> headers(h, clientId))
                .retrieve()
                .body(FileServiceDocument.class));
    }

    /** Streams the PDF to {@code target} (never held in memory). */
    public void downloadContent(String clientId, String documentId, Path target) {
        call("downloadContent", documentId, () -> restClient.get()
                .uri("/file/v1/documents/{id}/content", documentId)
                .headers(h -> headers(h, clientId))
                .exchange((request, response) -> {
                    HttpStatusCode status = response.getStatusCode();
                    if (status.isError()) {
                        byte[] errorBody = response.getBody().readAllBytes();
                        throw status.is4xxClientError()
                                ? HttpClientErrorException.create(status, response.getStatusText(),
                                        response.getHeaders(), errorBody, StandardCharsets.UTF_8)
                                : HttpServerErrorException.create(status, response.getStatusText(),
                                        response.getHeaders(), errorBody, StandardCharsets.UTF_8);
                    }
                    try (InputStream in = response.getBody()) {
                        Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
                    }
                    return null;
                }));
    }

    /**
     * Uploads the merged PDF as a new MERGED document in {@code documentGroupId}, for {@code clientId}
     * (who gets the callback). Retries 5xx and network errors; the same Idempotency-Key on every attempt
     * means a retry after a lost response returns the document the first attempt created instead of
     * making a second one.
     */
    public FileServiceDocument uploadMerged(String clientId, String documentGroupId, Path file, String fileName,
                                         String externalRef, String idempotencyKey) {
        RuntimeException last = null;
        for (int attempt = 1; attempt <= api.uploadAttempts(); attempt++) {
            try {
                return call("uploadDocument", null, () -> {
                    MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
                    body.add("file", new FileSystemResource(file) {
                        @Override
                        public String getFilename() {
                            return fileName;
                        }
                    });
                    body.add("documentGroupId", documentGroupId);
                    body.add("fileName", fileName);
                    body.add("sourceType", "MERGED");
                    if (externalRef != null) {
                        body.add("externalRef", externalRef);
                    }
                    return restClient.post()
                            .uri("/file/v1/documents")
                            .contentType(MediaType.MULTIPART_FORM_DATA)
                            .headers(h -> {
                                headers(h, clientId);
                                h.set("Idempotency-Key", idempotencyKey);
                            })
                            .body(body)
                            .retrieve()
                            .body(FileServiceDocument.class);
                });
            } catch (UpstreamException e) {           // 5xx / network: worth retrying
                last = e;
                Actions.warn(log, Actions.FILE_API_CALL, "retry", "Upload to file service failed; retrying",
                        "operation", "uploadDocument", LogFields.ATTEMPT, attempt, "error", e.getMessage());
                sleep(attempt);
            }
        }
        throw last;
    }

    // ------------------------------------------------------------------------------------------

    private void headers(HttpHeaders h, String clientId) {
        h.setBearerAuth(tokens.token());
        h.set(ON_BEHALF_OF, clientId);
        String correlationId = RequestLoggingFilter.currentCorrelationId();
        if (correlationId != null) {
            h.set(RequestLoggingFilter.CORRELATION_HEADER, correlationId);
        }
    }

    /** Runs one call: a single retry on 401 with a fresh token, logging, and error mapping. */
    private <T> T call(String operation, String documentId, Supplier<T> request) {
        long start = System.nanoTime();
        try {
            T result;
            try {
                result = request.get();
            } catch (HttpClientErrorException.Unauthorized e) {
                tokens.invalidate();       // token expired/revoked early: fetch a new one and try once more
                result = request.get();
            }
            Actions.info(log, Actions.FILE_API_CALL, "success", "File service API call succeeded",
                    "operation", operation, LogFields.DOCUMENT_ID, documentId, LogFields.DURATION_MS, ms(start));
            return result;
        } catch (RestClientResponseException e) {
            throw mapError(operation, documentId, e.getStatusCode(), e, start);
        } catch (RestClientException e) {          // connect/read timeout, I/O, TLS ...
            Actions.error(log, Actions.FILE_API_CALL, "failure", "File service API unreachable", e,
                    "operation", operation, LogFields.DOCUMENT_ID, documentId, LogFields.DURATION_MS, ms(start));
            throw new UpstreamException("File service unavailable (" + operation + ")", e);
        }
    }

    private RuntimeException mapError(String operation, String documentId, HttpStatusCode status,
                                      RestClientResponseException e, long start) {
        String detail = detailOf(e);
        Actions.warn(log, Actions.FILE_API_CALL, status.is4xxClientError() ? "rejected" : "failure",
                "File service API call failed", "operation", operation, LogFields.DOCUMENT_ID, documentId,
                "httpStatus", status.value(), "error", detail, LogFields.DURATION_MS, ms(start));
        if (status.value() == 404) {
            return new NotFoundException(documentId != null ? "Document " + documentId + " not found" : detail);
        }
        if (status.value() == 400 || status.value() == 413 || status.value() == 422) {
            return new BadRequestException(detail);
        }
        if (status.value() == 403 && "uploadDocument".equals(operation)) {
            return new ForbiddenException(detail);   // e.g. no access to the target document group
        }
        // 401/403 here mean merge's Apigee app or trust config is wrong; 5xx means the file service failed.
        return new UpstreamException("File service returned HTTP " + status.value() + " (" + operation + ")", e);
    }

    private static String detailOf(RestClientResponseException e) {
        try {
            ProblemDetail pd = e.getResponseBodyAs(ProblemDetail.class);
            if (pd != null && pd.getDetail() != null) {
                return pd.getDetail();
            }
        } catch (RuntimeException ignored) {
            // not problem+json
        }
        return "HTTP " + e.getStatusCode().value();
    }

    private static void sleep(int attempt) {
        try {
            Thread.sleep(1000L * attempt);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    private static long ms(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    /** Public URL of a document on the file service (Apigee) - used for the Location header. */
    public URI documentUri(String documentId) {
        return URI.create(api.baseUrl().toString().replaceAll("/+$", "") + "/file/v1/documents/" + documentId);
    }
}
