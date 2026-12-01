package com.simon.ledger.common;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ClientIpResolverTests {

    private static final String TRUSTED = "127.0.0.1/32,::1/128,172.16.0.0/12";

    @Test
    void ignoresForwardingHeadersFromUntrustedPeers() {
        ClientIpResolver resolver = new ClientIpResolver(TRUSTED);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("203.0.113.9");
        request.addHeader("X-Forwarded-For", "1.2.3.4");
        request.addHeader("X-Real-IP", "5.6.7.8");

        assertThat(resolver.resolve(request)).isEqualTo("203.0.113.9");
    }

    @Test
    void trustsRealIpHeaderOnlyFromConfiguredProxy() {
        ClientIpResolver resolver = new ClientIpResolver(TRUSTED);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("127.0.0.1");
        request.addHeader("X-Real-IP", "198.51.100.24");

        assertThat(resolver.resolve(request)).isEqualTo("198.51.100.24");
    }

    @Test
    void usesRightmostUntrustedForwardedHop() {
        ClientIpResolver resolver = new ClientIpResolver(TRUSTED);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("172.18.0.1");
        request.addHeader("X-Forwarded-For", "1.2.3.4, 198.51.100.24, 172.18.0.2");

        assertThat(resolver.resolve(request)).isEqualTo("198.51.100.24");
    }

    @Test
    void invalidRealIpFallsBackToForwardedChain() {
        ClientIpResolver resolver = new ClientIpResolver(TRUSTED);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("127.0.0.1");
        request.addHeader("X-Real-IP", "not-an-ip");
        request.addHeader("X-Forwarded-For", "198.51.100.24");

        assertThat(resolver.resolve(request)).isEqualTo("198.51.100.24");
    }

    @Test
    void trustedProxyWithNoHeadersUsesPeerAddress() {
        ClientIpResolver resolver = new ClientIpResolver(TRUSTED);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("127.0.0.1");

        assertThat(resolver.resolve(request)).isEqualTo("127.0.0.1");
    }

    @Test
    void ipv4MappedIpv6IsNormalized() {
        ClientIpResolver resolver = new ClientIpResolver(TRUSTED);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("::ffff:127.0.0.1");
        request.addHeader("X-Real-IP", "198.51.100.24");

        assertThat(resolver.resolve(request)).isEqualTo("198.51.100.24");
    }

    @Test
    void rejectsInvalidTrustedProxyConfiguration() {
        assertThatThrownBy(() -> new ClientIpResolver("127.0.0.1/33"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ClientIpResolver("not-an-ip"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
