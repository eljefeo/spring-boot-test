package com.example.docservice.file.api;

import com.example.docservice.longtermstorage.LongTermStorageService;
import com.example.docservice.common.BadRequestException;
import com.example.docservice.common.ForbiddenException;
import com.example.docservice.common.logging.Actions;
import com.example.docservice.common.logging.LogFields;
import com.example.docservice.common.StorageException;
import com.example.docservice.file.domain.Document;
import com.example.docservice.file.domain.SourceType;
import com.example.docservice.file.service.FileService;
import com.example.docservice.file.service.FileService.NewDocument;
import com.example.docservice.security.ClientContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * File service API.
 *
 *   POST /file/v1/documents                 multipart: file (PDF), documentGroupId, fileName?, externalRef?,
 *                                             sourceType?; header Idempotency-Key? -> 201 (new) or 200 (repeat)
 *   GET  /file/v1/documents?documentGroupId=&page=0&size=20
 *                                             documents in the client's groups (newest first)
 *   POST /file/v1/documents/lookup          { documentIds: [...] } -> the ones that exist AND the client can access
 *   GET  /file/v1/documents/{id}            metadata
 *   GET  /file/v1/documents/{id}/content    the PDF
 *   GET  /file/v1/documents/{id}/events     callback status for the document
 *   POST /file/v1/documents/{id}/long-term-storage    queue the document for long-term storage  { "reason": "..." }  -> 202
 *   GET  /file/v1/documents/{id}/long-term-storage   long-term storage status/history for the document
 *
 * Every endpoint acts for the client resolved by ClientContext: the caller itself, or the client named
 * in X-On-Behalf-Of when the caller is a trusted service (the merge service). Access is by document
 * group (DocumentAccessService): a document in a group the client isn't granted answers 404.
 */
@RestController
@RequestMapping("/file/v1/documents")
public class DocumentController {

    private static final Logger log = LoggerFactory.getLogger(DocumentController.class);

    public record LongTermStorageRequestBody(@Size(max = 255) String reason) {
    }

    public record LookupRequest(@NotEmpty @Size(max = 1000) List<@NotBlank @Size(max = 36) String> documentIds) {
    }

    /** {@code notFound}: ids that don't exist or that the client can't access (deliberately not distinguished). */
    public record LookupResponse(List<DocumentResponse> documents, List<String> notFound) {
    }

    private final FileService fileService;
    private final LongTermStorageService longTermStorage;
    private final ClientContext clients;

    public DocumentController(FileService fileService, LongTermStorageService longTermStorage, ClientContext clients) {
        this.fileService = fileService;
        this.longTermStorage = longTermStorage;
        this.clients = clients;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<DocumentResponse> upload(@RequestPart("file") MultipartFile file,
                                                   @RequestParam("documentGroupId") String documentGroupId,
                                                   @RequestParam(value = "fileName", required = false) String fileName,
                                                   @RequestParam(value = "externalRef", required = false) String externalRef,
                                                   @RequestParam(value = "sourceType", required = false) String sourceType,
                                                   @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
                                                   HttpServletRequest request) {
        ClientContext.Caller caller = clients.resolve(request);
        if (file.isEmpty()) {
            throw new BadRequestException("file is empty");
        }
        if (externalRef != null && externalRef.length() > 255) {
            throw new BadRequestException("externalRef must be at most 255 characters");
        }
        if (documentGroupId.isBlank() || documentGroupId.length() > 64) {
            throw new BadRequestException("documentGroupId must be 1-64 characters");
        }
        if (idempotencyKey != null && (idempotencyKey.isBlank() || idempotencyKey.length() > 100)) {
            throw new BadRequestException("Idempotency-Key must be 1-100 characters");
        }
        SourceType source = resolveSourceType(sourceType, caller);
        String name = fileName != null ? fileName : file.getOriginalFilename();

        FileService.RegisterResult result;
        try (InputStream in = file.getInputStream()) {
            result = fileService.registerDocument(new NewDocument(documentGroupId.trim(), caller.clientId(),
                    caller.callerId(), name, source, externalRef, idempotencyKey), in);
        } catch (IOException e) {
            throw new StorageException("Could not read upload", e);
        }
        Document doc = result.document();
        if (!result.created()) {
            return ResponseEntity.ok(DocumentResponse.from(doc));   // repeat of an earlier upload
        }
        return ResponseEntity
                .created(fileService.publicDocumentUri(doc.getDocumentId()))
                .body(DocumentResponse.from(doc));
    }

    /** Only trusted services (merge) may mark a document as anything other than a plain upload. */
    private SourceType resolveSourceType(String requested, ClientContext.Caller caller) {
        if (requested == null || requested.isBlank()) {
            return SourceType.UPLOAD;
        }
        SourceType type;
        try {
            type = SourceType.valueOf(requested.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("Unknown sourceType '" + requested + "'");
        }
        if (type != SourceType.UPLOAD && !clients.isTrustedService(caller.callerId())) {
            throw new ForbiddenException("sourceType " + type + " may only be set by an internal service");
        }
        return type;
    }

    @GetMapping
    public PageResponse<DocumentResponse> list(@RequestParam(required = false) String documentGroupId,
                                               @RequestParam(defaultValue = "0") int page,
                                               @RequestParam(defaultValue = "20") int size,
                                               HttpServletRequest request) {
        String clientId = clients.requireClientId(request);
        PageRequest pageable = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 200),
                Sort.by(Sort.Direction.DESC, "createdAt"));
        PageResponse<DocumentResponse> result =
                PageResponse.from(fileService.listDocuments(clientId, documentGroupId, pageable).map(DocumentResponse::from));
        Actions.info(log, Actions.DOCUMENT_LIST, "success", "Documents listed",
                LogFields.DOCUMENT_GROUP_ID, documentGroupId, "page", result.page(), "returned", result.content().size(), "total", result.totalElements());
        return result;
    }

    /** Batch metadata (used by merge to check all requested documents in one call). */
    @PostMapping(path = "/lookup", consumes = MediaType.APPLICATION_JSON_VALUE)
    public LookupResponse lookup(@Valid @RequestBody LookupRequest body, HttpServletRequest request) {
        String clientId = clients.requireClientId(request);
        List<String> ids = body.documentIds().stream().distinct().toList();
        List<Document> found = fileService.accessibleDocuments(clientId, ids);
        Set<String> foundIds = found.stream().map(Document::getDocumentId).collect(Collectors.toSet());
        List<String> notFound = ids.stream().filter(id -> !foundIds.contains(id)).toList();
        Actions.info(log, Actions.DOCUMENT_GET, "success", "Document lookup",
                "requested", ids.size(), "found", found.size(), "notFound", notFound.size());
        return new LookupResponse(found.stream().map(DocumentResponse::from).toList(), notFound);
    }

    @GetMapping("/{documentId}")
    public DocumentResponse get(@PathVariable String documentId, HttpServletRequest request) {
        Document doc = accessibleDocument(documentId, request);
        Actions.info(log, Actions.DOCUMENT_GET, "success", "Document metadata returned",
                LogFields.DOCUMENT_ID, documentId);
        return DocumentResponse.from(doc);
    }

    @GetMapping("/{documentId}/content")
    public ResponseEntity<Resource> content(@PathVariable String documentId, HttpServletRequest request) {
        Document doc = accessibleDocument(documentId, request);
        Path file = fileService.resolveFile(doc);
        Actions.info(log, Actions.DOCUMENT_DOWNLOAD, "success", "Document download started",
                LogFields.DOCUMENT_ID, documentId, "sizeBytes", doc.getFileSize());
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .contentLength(doc.getFileSize())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(doc.getFileName(), StandardCharsets.UTF_8).build().toString())
                .header("X-Content-SHA256", doc.getSha256())
                .body(new FileSystemResource(file));
    }

    @GetMapping("/{documentId}/events")
    public List<DocumentEventResponse> events(@PathVariable String documentId, HttpServletRequest request) {
        accessibleDocument(documentId, request);
        return fileService.getEvents(documentId).stream().map(DocumentEventResponse::from).toList();
    }

    @PostMapping("/{documentId}/long-term-storage")
    public ResponseEntity<LongTermStorageResponse> requestLongTermStorage(@PathVariable String documentId,
            @Valid @RequestBody(required = false) LongTermStorageRequestBody body,
            HttpServletRequest request) {
        Document doc = accessibleDocument(documentId, request);
        LongTermStorageService.LongTermStorageRequestResult result =
                longTermStorage.requestLongTermStorage(doc, clients.requireClientId(request), body != null ? body.reason() : null);
        // 202: queued for the long-term storage worker. 200: an active long-term storage already existed.
        return ResponseEntity.status(result.created() ? HttpStatus.ACCEPTED : HttpStatus.OK)
                .body(LongTermStorageResponse.from(result.longTermStorage()));
    }

    @GetMapping("/{documentId}/long-term-storage")
    public List<LongTermStorageResponse> longTermStorageStatus(@PathVariable String documentId, HttpServletRequest request) {
        accessibleDocument(documentId, request);
        return longTermStorage.history(documentId).stream().map(LongTermStorageResponse::from).toList();
    }

    private Document accessibleDocument(String documentId, HttpServletRequest request) {
        return fileService.getAccessibleDocument(clients.requireClientId(request), documentId);
    }
}
