package com.example.docservice.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.util.List;

/**
 * Inbound security settings ("docservice.security.*").
 *
 * Tomcat does the mTLS handshake (see deploy/tomcat/server.xml). This app then checks that the
 * presented certificate is Apigee's, because any certificate signed by a CA in the truststore would
 * otherwise pass the handshake.
 */
@ConfigurationProperties(prefix = "docservice.security")
public record SecurityProperties(
        /** Turn off only for local development without TLS. */
        @DefaultValue("true") boolean requireClientCertificate,
        /**
         * Subject DNs allowed to call the API (the Apigee client certificate), RFC 2253 form, e.g.
         * "CN=apigee-prod.example.com,OU=API,O=Example Corp,C=US". Empty list = accept any cert that
         * passed the Tomcat handshake.
         */
        @DefaultValue List<String> allowedSubjectDns,
        /** Paths that skip the certificate check (VIP health probe). Prefix match. */
        @DefaultValue("/actuator/health") List<String> unauthenticatedPaths,
        /**
         * Header Apigee sets from the OAuth token's client/app id. Trusted only because mTLS proves the
         * request came through Apigee. Apigee must strip any inbound copy of this header from clients.
         */
        @DefaultValue("X-Client-Id") String clientIdHeader,
        /**
         * Header a trusted internal service (e.g. merge) uses to act for an end client:
         * "X-On-Behalf-Of: acme". Honoured ONLY when the authenticated caller (clientIdHeader) is in
         * trustedServiceClientIds; anyone else sending it gets 403. Apigee must strip it from
         * external client requests, like X-Client-Id.
         */
        @DefaultValue("X-On-Behalf-Of") String onBehalfOfHeader,
        /** Apigee app/client ids of internal services allowed to use onBehalfOfHeader. */
        @DefaultValue List<String> trustedServiceClientIds,
        /**
         * Client ids allowed to call the /ops/v1/** endpoints (run a worker now, view worker status).
         * Empty = ops endpoints are closed to everyone.
         */
        @DefaultValue List<String> opsClientIds) {
}
