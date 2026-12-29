package com.anish.e_commerce.config;

import static org.assertj.core.api.Assertions.assertThat;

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
}
