package com.example.docservice.security;

import com.example.docservice.common.logging.Actions;
import com.example.docservice.config.SecurityProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import javax.security.auth.x500.X500Principal;
import java.io.IOException;
import java.security.cert.X509Certificate;
import java.util.List;

/**
 * Second half of mTLS. Tomcat has already verified the certificate chain against its truststore
 * during the TLS handshake; this filter makes sure the certificate is specifically Apigee's
 * (subject DN allow-list), so a different cert from the same CA cannot call the API.
 *
 * If the VIP's health probe cannot present a client cert, set the Tomcat connector to
 * certificateVerification="optional": this filter still rejects every non-health request that
 * arrives without an allowed certificate.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class ClientCertificateFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(ClientCertificateFilter.class);
    static final String CERT_ATTRIBUTE = "jakarta.servlet.request.X509Certificate";

    private final SecurityProperties props;
    private final List<X500Principal> allowedSubjects;

    public ClientCertificateFilter(SecurityProperties props) {
        this.props = props;
        // X500Principal.equals() normalises spacing/case, so DN formatting differences do not matter.
        this.allowedSubjects = props.allowedSubjectDns().stream().map(X500Principal::new).toList();
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!props.requireClientCertificate()) {
            return true;
        }
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return props.unauthenticatedPaths().stream().anyMatch(path::startsWith);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {

        X509Certificate[] chainCerts = (X509Certificate[]) request.getAttribute(CERT_ATTRIBUTE);
        if (chainCerts == null || chainCerts.length == 0) {
            Actions.warn(log, Actions.AUTH, "rejected", "Request without client certificate",
                    "remoteAddr", request.getRemoteAddr());
            reject(response, "Client certificate required");
            return;
        }
        X500Principal subject = chainCerts[0].getSubjectX500Principal();
        if (!allowedSubjects.isEmpty() && !allowedSubjects.contains(subject)) {
            Actions.warn(log, Actions.AUTH, "rejected", "Client certificate not in allow-list",
                    "certSubject", subject.getName(), "remoteAddr", request.getRemoteAddr());
            reject(response, "Client certificate not authorised");
            return;
        }
        chain.doFilter(request, response);
    }

    private static void reject(HttpServletResponse response, String detail) throws IOException {
        response.setStatus(HttpStatus.FORBIDDEN.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.getWriter().write("{\"status\":403,\"title\":\"Forbidden\",\"detail\":\"" + detail + "\"}");
    }
}
