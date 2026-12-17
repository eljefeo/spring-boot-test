package com.example.docservice.security;

import com.example.docservice.common.BadRequestException;
import com.example.docservice.common.ForbiddenException;
import com.example.docservice.config.SecurityProperties;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.regex.Pattern;

/**
 * Works out who a request is for.
 *
 *  callerId  = the Apigee app that authenticated (X-Client-Id, set by Apigee from the OAuth token)
 *  clientId  = the client the request acts for, i.e. who owns the documents it reads or creates
 *
 * Normally they are the same. A trusted internal service (merge) calls with its own token and
 * names the end client in X-On-Behalf-Of; that is honoured only if callerId is listed in
 * docservice.security.trusted-service-client-ids. Which documents a client may see is decided by
 * document-group grants in the file service (DocumentAccessService).
 */
@Component
public class ClientContext {

    private static final Pattern VALID_ID = Pattern.compile("[A-Za-z0-9._:-]{1,64}");

    private final SecurityProperties props;

    public ClientContext(SecurityProperties props) {
        this.props = props;
    }

    /**
     * @param clientId    effective client (document owner) for this request
     * @param callerId    authenticated Apigee app that made the call
     * @param onBehalfOf  true when a trusted service is acting for clientId
     */
    public record Caller(String clientId, String callerId, boolean onBehalfOf) {
    }

    public Caller resolve(HttpServletRequest request) {
        String callerId = validId(request.getHeader(props.clientIdHeader()), props.clientIdHeader());
        String onBehalfOf = request.getHeader(props.onBehalfOfHeader());
        if (!StringUtils.hasText(onBehalfOf)) {
            return new Caller(callerId, callerId, false);
        }
        if (!isTrustedService(callerId)) {
            throw new ForbiddenException(props.onBehalfOfHeader() + " is not allowed for this caller");
        }
        return new Caller(validId(onBehalfOf, props.onBehalfOfHeader()), callerId, true);
    }

    /** Effective client id (document owner) for this request. */
    public String requireClientId(HttpServletRequest request) {
        return resolve(request).clientId();
    }

    public boolean isTrustedService(String callerId) {
        return props.trustedServiceClientIds().contains(callerId);
    }

    private static String validId(String value, String header) {
        if (!StringUtils.hasText(value)) {
            throw new BadRequestException("Missing " + header + " header");
        }
        String v = value.trim();
        if (!VALID_ID.matcher(v).matches()) {
            throw new BadRequestException("Invalid " + header + " header");
        }
        return v;
    }
}
