package com.example.docservice.merge.client;

import com.example.docservice.common.OutboundHttp;
import com.example.docservice.common.UpstreamException;
import com.example.docservice.common.logging.Actions;
import com.example.docservice.common.logging.LogFields;
import com.example.docservice.config.MergeServiceProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.time.Instant;

/**
 * Gets and caches merge's own OAuth 2.0 access token from Apigee (client-credentials grant).
 *
 * One token is shared by all requests and refreshed shortly before it expires; if the file service answers
 * 401 the token is dropped and fetched again once (see FileApiClient).
 *
 * Sends the client id/secret as HTTP Basic auth, the usual Apigee setup. If your Apigee token
 * endpoint wants them as form fields instead, change {@link #fetch()}.
 */
@Component
public class ApigeeTokenProvider {

    private static final Logger log = LoggerFactory.getLogger(ApigeeTokenProvider.class);

    record TokenResponse(@JsonProperty("access_token") String accessToken,
                         @JsonProperty("expires_in") Long expiresIn) {
    }

    private final MergeServiceProperties.OAuth oauth;
    private final RestClient restClient;

    private String token;
    private Instant refreshAt = Instant.EPOCH;

    public ApigeeTokenProvider(MergeServiceProperties props, RestClient.Builder builder) {
        this.oauth = props.oauth();
        MergeServiceProperties.FileApi api = props.fileApi();
        this.restClient = builder
                .requestFactory(OutboundHttp.requestFactory(api.connectTimeout(), Duration.ofSeconds(30), api.tls()))
                .build();
    }

    public synchronized String token() {
        if (token == null || Instant.now().isAfter(refreshAt)) {
            fetch();
        }
        return token;
    }

    /** Called after a 401: the next token() call fetches a fresh token. */
    public synchronized void invalidate() {
        token = null;
    }

    private void fetch() {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        if (StringUtils.hasText(oauth.scope())) {
            form.add("scope", oauth.scope());
        }
        long start = System.nanoTime();
        TokenResponse response;
        try {
            response = restClient.post()
                    .uri(oauth.tokenUrl())
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .headers(h -> h.setBasicAuth(oauth.clientId(), oauth.clientSecret()))
                    .body(form)
                    .retrieve()
                    .body(TokenResponse.class);
        } catch (RuntimeException e) {
            Actions.error(log, Actions.TOKEN_FETCH, "failure", "Could not get Apigee access token", e,
                    "tokenUrl", oauth.tokenUrl());
            throw new UpstreamException("Could not authenticate to Apigee", e);
        }
        if (response == null || !StringUtils.hasText(response.accessToken())) {
            throw new UpstreamException("Apigee token response had no access_token");
        }
        long lifetime = response.expiresIn() != null ? response.expiresIn() : 300;
        token = response.accessToken();
        refreshAt = Instant.now().plusSeconds(Math.max(10, lifetime - oauth.refreshBeforeExpiry().toSeconds()));
        // Never log the token itself.
        Actions.info(log, Actions.TOKEN_FETCH, "success", "Apigee access token obtained",
                "expiresInSeconds", lifetime, LogFields.DURATION_MS, (System.nanoTime() - start) / 1_000_000);
    }
}
