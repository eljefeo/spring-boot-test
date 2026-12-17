package com.example.docservice.file.access;

import com.example.docservice.common.ForbiddenException;
import com.example.docservice.common.NotFoundException;
import com.example.docservice.common.logging.Actions;
import com.example.docservice.common.logging.LogFields;
import com.example.docservice.file.domain.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Document-group access rules. Every document belongs to one DOCUMENT_GROUP; a client may read,
 * upload to, archive and merge documents only in groups it is granted in CLIENT_DOCUMENT_GROUP.
 *
 *  - reading a document in a group you can't access answers 404 (ids can't be probed)
 *  - uploading into a group you can't access answers 403
 *
 * "Client" here is the effective client from ClientContext: for merge's calls that is the end
 * client named in X-On-Behalf-Of, so merge can never reach more than that client could itself.
 */
@Service
public class DocumentAccessService {

    private static final Logger log = LoggerFactory.getLogger(DocumentAccessService.class);

    private final JdbcTemplate jdbc;

    public DocumentAccessService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean hasGroupAccess(String clientId, String documentGroupId) {
        Integer n = jdbc.queryForObject("""
                SELECT COUNT(*) FROM client_document_group
                 WHERE client_id = ? AND document_group_id = ?""", Integer.class, clientId, documentGroupId);
        return n != null && n > 0;
    }

    /** Groups this client can access (for listing). */
    public List<String> groupsFor(String clientId) {
        return jdbc.queryForList("""
                SELECT document_group_id FROM client_document_group
                 WHERE client_id = ? ORDER BY document_group_id""", String.class, clientId);
    }

    /** For uploads: 403 if the client may not put documents into this group. */
    public void requireGroupAccess(String clientId, String documentGroupId) {
        if (!hasGroupAccess(clientId, documentGroupId)) {
            Actions.warn(log, "access.group", "rejected", "Client has no access to document group",
                    LogFields.CLIENT_ID, clientId, LogFields.DOCUMENT_GROUP_ID, documentGroupId);
            throw new ForbiddenException("No access to document group '" + documentGroupId + "'");
        }
    }

    /** For reads: 404 if the client may not see this document (same answer as "doesn't exist"). */
    public void requireDocumentAccess(String clientId, Document doc) {
        if (!hasGroupAccess(clientId, doc.getDocumentGroupId())) {
            Actions.warn(log, "access.document", "rejected", "Client has no access to the document's group",
                    LogFields.CLIENT_ID, clientId, LogFields.DOCUMENT_ID, doc.getDocumentId(),
                    LogFields.DOCUMENT_GROUP_ID, doc.getDocumentGroupId());
            throw new NotFoundException("Document " + doc.getDocumentId() + " not found");
        }
    }
}
