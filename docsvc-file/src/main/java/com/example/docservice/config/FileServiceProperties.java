package com.example.docservice.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.net.URI;
import java.nio.file.Path;

/**
 * File service settings, bound from "file.*". Feedback (client callback) settings are in
 * {@link FeedbackProperties}, long-term storage in {@link LongTermStorageProperties}.
 */
@Validated
@ConfigurationProperties(prefix = "file")
public record FileServiceProperties(
        @Valid @NotNull Storage storage,
        /** Public (Apigee) base URL clients use for documents; goes into callback payloads and Location headers. */
        @NotNull URI publicBaseUrl) {

    public record Storage(
            /** NAS mount point, identical on both servers, e.g. /mnt/nas/documents */
            @NotNull Path basePath) {
    }
}
