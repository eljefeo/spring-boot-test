package com.example.docservice.longtermstorage;

import com.example.docservice.common.OutboundHttp;
import com.example.docservice.common.logging.RequestLoggingFilter;
import com.example.docservice.config.LongTermStorageProperties;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Generic archive call: multipart/form-data POST to long-term-storage.endpoint-url with two parts,
 *   metadata : JSON (longTermStorageId, documentId, clientId, fileName, sha256, ...)
 *   file     : the PDF (streamed from the NAS)
 * and reads the archive system's id from the JSON response field long-term-storage.response-id-field.
 *
 * ADAPT THIS CLASS to the real archive API (JSON+base64, a two-step upload, SOAP, ...). Nothing else
 * in the app depends on the wire format.
 *
 * Idempotency-Key = "lts-{longTermStorageId}" lets the archive system ignore a repeat if a server
 * crashes after the upload succeeded but before COMPLETED was committed (at-least-once delivery).
 */
@Component
public class HttpLongTermStorageGateway implements LongTermStorageGateway {

    private final LongTermStorageProperties props;
    private final RestClient restClient;

    public HttpLongTermStorageGateway(LongTermStorageProperties props, RestClient.Builder builder) {
        this.props = props;
        this.restClient = builder
                .requestFactory(OutboundHttp.requestFactory(props.connectTimeout(), props.readTimeout(), props.tls()))
                .build();
    }

    @Override
    public String archive(ClaimedLongTermStorage a, Path file) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("longTermStorageId", a.longTermStorageId());
        metadata.put("documentId", a.documentId());
        metadata.put("clientId", a.clientId());
        metadata.put("fileName", a.fileName());
        metadata.put("fileSize", a.fileSize());
        metadata.put("sha256", a.sha256());
        metadata.put("sourceType", a.sourceType());
        metadata.put("externalRef", a.externalRef());
        metadata.put("reason", a.reason());

        HttpHeaders jsonPart = new HttpHeaders();
        jsonPart.setContentType(MediaType.APPLICATION_JSON);
        HttpHeaders pdfPart = new HttpHeaders();
        pdfPart.setContentType(MediaType.APPLICATION_PDF);

        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        body.add("metadata", new HttpEntity<>(metadata, jsonPart));
        body.add("file", new HttpEntity<>(new FileSystemResource(file) {
            @Override
            public String getFilename() {
                return a.fileName();   // archive sees the client's file name, not the NAS uuid name
            }
        }, pdfPart));

        JsonNode response = restClient.post()
                .uri(props.endpointUrl())
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .header("Idempotency-Key", "lts-" + a.longTermStorageId())
                .headers(h -> {
                    if (a.correlationId() != null) {
                        h.set(RequestLoggingFilter.CORRELATION_HEADER, a.correlationId());
                    }
                    if (props.headers() != null) {
                        props.headers().forEach(h::set);
                    }
                })
                .body(body)
                .retrieve()              // 4xx/5xx -> RestClientResponseException
                .body(JsonNode.class);

        if (response == null || props.responseIdField() == null || props.responseIdField().isBlank()) {
            return null;
        }
        JsonNode id = response.get(props.responseIdField());
        return id == null || id.isNull() ? null : id.asText();
    }
}
