package com.example.docservice;

import com.example.docservice.config.LongTermStorageProperties;
import com.example.docservice.config.FeedbackProperties;
import com.example.docservice.config.FileServiceProperties;
import com.example.docservice.config.TlsSettings;
import com.example.docservice.config.WorkerSettings;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

/** Builds configuration records without Spring for plain unit tests. */
public final class TestProperties {

    private TestProperties() {
    }

    /** threads=1, maxAttempts=3, backoff 30s doubling, capped at 5 min. */
    public static WorkerSettings worker() {
        return new WorkerSettings(true, Duration.ofMinutes(5), Duration.ofSeconds(30), 1, 10, 3,
                Duration.ofSeconds(30), Duration.ofMinutes(5), Duration.ofSeconds(60));
    }

    public static FileServiceProperties fileService(Path basePath) {
        return new FileServiceProperties(new FileServiceProperties.Storage(basePath),
                URI.create("https://api.example.com/file-service"));
    }

    /** One known client "acme"; worker() settings. */
    public static FeedbackProperties feedback() {
        return new FeedbackProperties(worker(), Duration.ofSeconds(5), Duration.ofSeconds(15), TlsSettings.none(),
                Map.of("acme", new FeedbackProperties.ClientConfig(URI.create("https://acme.test/cb"), Map.of(), true)));
    }

    public static LongTermStorageProperties longTermStorage() {
        return new LongTermStorageProperties(URI.create("https://archive.test/api"), Map.of(), "archiveId",
                Duration.ofSeconds(5), Duration.ofSeconds(30), TlsSettings.none(), worker());
    }
}
