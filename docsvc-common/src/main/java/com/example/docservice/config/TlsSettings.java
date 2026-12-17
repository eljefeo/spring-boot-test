package com.example.docservice.config;

import java.nio.file.Path;

/** Optional client certificate / truststore (PKCS12) for an outbound HTTPS call. All null = JVM defaults. */
public record TlsSettings(
        Path keyStore,
        String keyStorePassword,
        Path trustStore,
        String trustStorePassword) {

    public static TlsSettings none() {
        return new TlsSettings(null, null, null, null);
    }

    public boolean enabled() {
        return keyStore != null || trustStore != null;
    }
}
