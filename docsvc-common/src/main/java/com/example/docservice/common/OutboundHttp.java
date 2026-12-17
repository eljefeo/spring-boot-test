package com.example.docservice.common;

import com.example.docservice.config.TlsSettings;
import org.springframework.http.client.JdkClientHttpRequestFactory;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;

/** Builds the JDK-HttpClient-backed request factory used for every outbound call (callbacks, archive). */
public final class OutboundHttp {

    private OutboundHttp() {
    }

    public static JdkClientHttpRequestFactory requestFactory(Duration connectTimeout, Duration readTimeout,
                                                             TlsSettings tls) {
        HttpClient.Builder http = HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER);
        if (tls != null && tls.enabled()) {
            http.sslContext(sslContext(tls));
        }
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http.build());
        factory.setReadTimeout(readTimeout);
        return factory;
    }

    private static SSLContext sslContext(TlsSettings tls) {
        try {
            KeyManagerFactory kmf = null;
            if (tls.keyStore() != null) {
                KeyStore ks = load(tls.keyStore(), tls.keyStorePassword());
                kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
                kmf.init(ks, chars(tls.keyStorePassword()));
            }
            TrustManagerFactory tmf = null;
            if (tls.trustStore() != null) {
                KeyStore ts = load(tls.trustStore(), tls.trustStorePassword());
                tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
                tmf.init(ts);
            }
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(kmf != null ? kmf.getKeyManagers() : null, tmf != null ? tmf.getTrustManagers() : null, null);
            return ctx;
        } catch (Exception e) {
            throw new IllegalStateException("Cannot build outbound TLS context", e);
        }
    }

    private static KeyStore load(Path path, String password) throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(path)) {
            ks.load(in, chars(password));
        }
        return ks;
    }

    private static char[] chars(String s) {
        return s == null ? new char[0] : s.toCharArray();
    }
}
