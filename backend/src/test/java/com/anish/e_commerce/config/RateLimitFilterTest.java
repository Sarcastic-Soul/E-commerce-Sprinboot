package com.anish.e_commerce.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RateLimitFilterTest {

    private final SharedRateLimiter shared = mock(SharedRateLimiter.class);

    @SuppressWarnings("unchecked")
    private RateLimitFilter filter(String store) {
        ObjectProvider<SharedRateLimiter> provider = mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(shared);
        return new RateLimitFilter(store, "x-real-ip", provider);
    }

    private static int status(RateLimitFilter filter, String path, String ip) throws Exception {
        var request = new MockHttpServletRequest("POST", path);
        request.addHeader("x-real-ip", ip);
        request.addHeader("X-Forwarded-For", "6.6.6.6");
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response.getStatus();
    }

    @Test
    void loginsAreCountedInTheDatabaseByTheRealAddress() throws Exception {
        RateLimitFilter filter = filter("database");
        when(shared.allow("auth:1.1.1.1", 10)).thenReturn(true);
        when(shared.allow("auth:2.2.2.2", 10)).thenReturn(false);

        assertThat(status(filter, "/api/auth/login", "1.1.1.1")).isEqualTo(200);
        assertThat(status(filter, "/api/auth/signup", "2.2.2.2")).isEqualTo(429);
        verify(shared).allow("auth:1.1.1.1", 10);
    }

    @Test
    void otherRequestsNeverTouchTheSharedCount() throws Exception {
        RateLimitFilter filter = filter("database");
        when(shared.allow(anyString(), anyInt())).thenReturn(false);

        assertThat(status(filter, "/api/products", "1.1.1.1")).isEqualTo(200);
        assertThat(status(filter, "/api/auth/me", "1.1.1.1")).isEqualTo(200);
        verifyNoInteractions(shared);
    }

    @Test
    void inMemoryTheEleventhLoginInAMinuteIsRefusedPerAddress() throws Exception {
        RateLimitFilter filter = filter("memory");
        for (int i = 0; i < 10; i++) {
            assertThat(status(filter, "/api/auth/login", "1.1.1.1")).isEqualTo(200);
        }
        assertThat(status(filter, "/api/auth/login", "1.1.1.1")).isEqualTo(429);
        assertThat(status(filter, "/api/auth/login", "2.2.2.2")).isEqualTo(200);
        verifyNoInteractions(shared);
    }
}
