package com.anish.e_commerce.config;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class OriginCheckFilterTest {

    private final OriginCheckFilter filter = new OriginCheckFilter("s3cret");

    private boolean letsThrough(String header) throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/products");
        if (header != null) request.addHeader(OriginCheckFilter.HEADER, header);
        var response = new MockHttpServletResponse();
        var chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        boolean passed = chain.getRequest() != null;
        assertThat(response.getStatus()).isEqualTo(passed ? 200 : 403);
        return passed;
    }

    @Test
    void onlyRequestsWithTheSecretPass() throws Exception {
        assertThat(letsThrough("s3cret")).isTrue();
        assertThat(letsThrough("wrong")).isFalse();
        assertThat(letsThrough("")).isFalse();
        assertThat(letsThrough(null)).isFalse();
    }

    @Test
    void theAppSeesTheShopsAddressInsteadOfApiGateways() throws Exception {
        String gateway = "abc.execute-api.ap-south-1.amazonaws.com";
        var request = new MockHttpServletRequest("GET", "/api/products");
        request.setServerName(gateway);
        request.setLocalAddr(null); // as on Lambda
        request.addHeader(OriginCheckFilter.HEADER, "s3cret");
        request.addHeader("Forwarded", "by=1.1.1.1;for=2.2.2.2;host=" + gateway + ";proto=https");
        request.addHeader("X-Forwarded-Host", "shop.example");
        request.addHeader("X-Forwarded-Proto", "https");
        request.addHeader("X-Forwarded-Port", "443");
        var chain = new MockFilterChain();

        filter.doFilter(request, new MockHttpServletResponse(), chain);

        var seen = (HttpServletRequest) chain.getRequest();
        assertThat(seen.getRequestURL()).hasToString("https://shop.example/api/products");
    }
}
