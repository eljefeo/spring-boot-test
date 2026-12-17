package com.example.docservice.merge.service;

import com.example.docservice.merge.client.FileApiClient;
import com.example.docservice.merge.client.FileServiceDocument;
import com.example.docservice.common.BadRequestException;
import com.example.docservice.common.NotFoundException;
import com.example.docservice.common.logging.Actions;
import com.example.docservice.common.logging.LogFields;
import com.example.docservice.config.MergeServiceProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * "May this client merge these documents?" Answered by the file service, which owns the document-group
 * grants: one lookup call, made on behalf of the client, returns only the documents the client can
 * access. Then every document must be in the requested group.
 *
 * Used twice: when the request comes in (to reject it straight away) and again by the worker right
 * before downloading (grants may have changed while the row waited).
 */
@Component
public class DocumentGroupCheck {

    private static final Logger log = LoggerFactory.getLogger(DocumentGroupCheck.class);

    private final FileApiClient fileApi;
    private final MergeServiceProperties props;

    public DocumentGroupCheck(FileApiClient fileApi, MergeServiceProperties props) {
        this.fileApi = fileApi;
        this.props = props;
    }

    /**
     * @return metadata per distinct document id, in first-seen order
     * @throws NotFoundException   a document doesn't exist or the client can't access it
     * @throws BadRequestException a document is outside the requested group, or the size limit is exceeded
     */
    public Map<String, FileServiceDocument> verify(String clientId, String documentGroupId, List<String> documentIds) {
        List<String> distinct = List.copyOf(new LinkedHashSet<>(documentIds));
        FileApiClient.LookupResult result = fileApi.lookup(clientId, distinct);

        if (result.notFound() != null && !result.notFound().isEmpty()) {
            Actions.warn(log, Actions.MERGE_REQUEST, "rejected", "Documents missing or not accessible",
                    LogFields.CLIENT_ID, clientId, "documentIds", result.notFound());
            throw new NotFoundException("Documents not found: " + result.notFound());
        }
        Map<String, FileServiceDocument> byId = new LinkedHashMap<>();
        result.documents().forEach(d -> byId.put(d.documentId(), d));

        List<String> outsideGroup = distinct.stream()
                .filter(id -> !documentGroupId.equals(byId.get(id).documentGroupId()))
                .toList();
        if (!outsideGroup.isEmpty()) {
            Actions.warn(log, Actions.MERGE_REQUEST, "rejected", "Documents outside the requested group",
                    LogFields.CLIENT_ID, clientId, LogFields.DOCUMENT_GROUP_ID, documentGroupId,
                    "documentIds", outsideGroup);
            throw new BadRequestException("Documents not in document group '" + documentGroupId + "': " + outsideGroup);
        }

        long totalBytes = documentIds.stream().mapToLong(id -> byId.get(id).fileSize()).sum();
        if (totalBytes > props.maxTotalBytes()) {
            throw new BadRequestException("Combined size " + totalBytes + " bytes exceeds limit of " + props.maxTotalBytes());
        }
        return byId;
    }
}
