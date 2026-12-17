package com.example.docservice.security;

import com.example.docservice.common.BadRequestException;
import com.example.docservice.common.ForbiddenException;
import com.example.docservice.config.SecurityProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ClientContextTest {

    private final ClientContext ctx = new ClientContext(new SecurityProperties(true, List.of(),
            List.of("/actuator/health"), "X-Client-Id", "X-On-Behalf-Of",
            List.of("docsvc-merge"), List.of("docsvc-ops")));

    private static MockHttpServletRequest request(String clientId, String onBehalfOf) {
        MockHttpServletRequest r = new MockHttpServletRequest();
        if (clientId != null) {
            r.addHeader("X-Client-Id", clientId);
        }
        if (onBehalfOf != null) {
            r.addHeader("X-On-Behalf-Of", onBehalfOf);
        }
        return r;
    }

    @Test
    void normalClientActsForItself() {
        ClientContext.Caller c = ctx.resolve(request("acme", null));
        assertThat(c.clientId()).isEqualTo("acme");
        assertThat(c.callerId()).isEqualTo("acme");
        assertThat(c.onBehalfOf()).isFalse();
    }

    @Test
    void trustedServiceActsForTheNamedClient() {
        ClientContext.Caller c = ctx.resolve(request("docsvc-merge", "acme"));
        assertThat(c.clientId()).isEqualTo("acme");
        assertThat(c.callerId()).isEqualTo("docsvc-merge");
        assertThat(c.onBehalfOf()).isTrue();
    }

    @Test
    void ordinaryClientCannotImpersonateAnother() {
        assertThatThrownBy(() -> ctx.resolve(request("acme", "globex")))
                .isInstanceOf(ForbiddenException.class);
    }

    @Test
    void missingOrMalformedIdsAreRejected() {
        assertThatThrownBy(() -> ctx.resolve(request(null, null))).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> ctx.resolve(request("bad id with spaces", null))).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> ctx.resolve(request("docsvc-merge", "../etc"))).isInstanceOf(BadRequestException.class);
    }
}
