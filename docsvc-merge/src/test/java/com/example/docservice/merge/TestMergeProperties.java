package com.example.docservice.merge;

import com.example.docservice.config.MergeServiceProperties;
import com.example.docservice.config.TlsSettings;
import com.example.docservice.config.WorkerSettings;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;

/** MergeServiceProperties for plain unit tests (no Spring). maxAttempts = 3, backoff 60s doubling. */
public final class TestMergeProperties {

    private TestMergeProperties() {
    }

    public static MergeServiceProperties with(Path tempPath, long maxTotalBytes) {
        return new MergeServiceProperties(500, maxTotalBytes, tempPath,
                URI.create("https://api.test/merge-service"), Duration.ofMinutes(30),
                new WorkerSettings(true, Duration.ofMinutes(5), Duration.ofSeconds(40), 1, 20, 3,
                        Duration.ofSeconds(60), Duration.ofMinutes(30), Duration.ofSeconds(30)),
                new MergeServiceProperties.FileApi(URI.create("https://api.test/file-service"), Duration.ofSeconds(5),
                        Duration.ofSeconds(30), 3, TlsSettings.none()),
                new MergeServiceProperties.OAuth(URI.create("https://api.test/token"), "docsvc-merge", "secret",
                        null, Duration.ofSeconds(60)));
    }
}
