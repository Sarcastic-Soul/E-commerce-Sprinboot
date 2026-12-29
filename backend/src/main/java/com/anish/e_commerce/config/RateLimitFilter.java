package com.anish.e_commerce.config;

import tools.jackson.databind.ObjectMapper;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Slf4j
public class RateLimitFilter extends OncePerRequestFilter {

    /**
     * Upper bound on tracked client IPs. Without a cap the map grows for every
     * distinct (and trivially forgeable) address we ever see, which is a slow
     * memory leak and a cheap way to exhaust the heap.
     */
    private static final int MAX_TRACKED_CLIENTS = 10_000;

    /** Access-ordered LRU: the least recently seen client is dropped once full. */
    private final Map<String, Bucket> cache = Collections.synchronizedMap(
        new LinkedHashMap<>(256, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Bucket> eldest) {
                return size() > MAX_TRACKED_CLIENTS;
            }
        }
    );

    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * Auth and catalog need opposite limits. 10/min is a brute-force budget; catalog
     * browsing blows past 30/min on its own — the search box fires one request per
     * 500ms debounce pause, plus one per filter change and per page turn.
     */
    private static final int AUTH_LIMIT = 10;
    private static final int CATALOG_LIMIT = 120;
    /** Runs of the Rush demo; each is a few hundred transactions. */
    private static final int RUSH_LIMIT = 4;

    /**
     * Where the login/signup and Rush limits are counted: "memory" (this JVM) or "database".
     * Memory is fine for one long-running server. On serverless, instances come and
     * go and several can run at once, each with its own counters, so a brute-force
     * run could spread across them; "database" shares one count. Catalog buckets stay
     * in memory everywhere: that limit only stops spam, so being per instance is
     * fine, and it avoids a database write on every product request.
     */
    private final String authStore;

    /**
     * Header holding the real client IP, set by the platform's edge (our CloudFront
     * function sets x-client-ip and overwrites any client-supplied value). Blank means fall back to
     * the last X-Forwarded-For hop.
     */
    private final String clientIpHeader;

    // Lazy: @WebMvcTest slices build this filter without a database.
    private final ObjectProvider<SharedRateLimiter> sharedLimiter;

    public RateLimitFilter(
        @Value("${app.rate-limit.auth-store:memory}") String authStore,
        @Value("${app.client-ip-header:}") String clientIpHeader,
        ObjectProvider<SharedRateLimiter> sharedLimiter
    ) {
        this.authStore = authStore;
        this.clientIpHeader = clientIpHeader;
        this.sharedLimiter = sharedLimiter;
    }

    private static Bandwidth limitFor(int capacity) {
        return Bandwidth.builder()
            .capacity(capacity)
            .refillGreedy(capacity, Duration.ofMinutes(1))
            .build();
    }

    /** Returns true when the request may go ahead. */
    private boolean tryConsume(String scope, String key, int capacity) {
        if (!"catalog".equals(scope) && "database".equalsIgnoreCase(authStore)) {
            return sharedLimiter.getObject().allow(key, capacity);
        }
        return cache
            .computeIfAbsent(key, k -> Bucket.builder().addLimit(limitFor(capacity)).build())
            .tryConsume(1);
    }

    /**
     * X-Forwarded-For is appended to by each proxy, so the value our own reverse
     * proxy added is the *last* entry. Anything to the left of it was supplied by
     * the client and can be forged, which would let a caller mint a fresh bucket
     * per request and bypass the limit entirely.
     */
    private String resolveClientIp(HttpServletRequest request) {
        if (!clientIpHeader.isBlank()) {
            String fromEdge = request.getHeader(clientIpHeader);
            if (fromEdge != null && !fromEdge.isBlank()) {
                return fromEdge.trim();
            }
        }
        String forwardedFor = request.getHeader("X-Forwarded-For");
        if (forwardedFor != null && !forwardedFor.isBlank()) {
            String[] hops = forwardedFor.split(",");
            for (int i = hops.length - 1; i >= 0; i--) {
                String hop = hops[i].trim();
                if (!hop.isEmpty()) {
                    return hop;
                }
            }
        }
        return request.getRemoteAddr();
    }

    @Override
    protected void doFilterInternal(
        HttpServletRequest request,
        HttpServletResponse response,
        FilterChain filterChain
    ) throws ServletException, IOException {
        String path = request.getRequestURI();

        Integer capacity = null;
        String scope = null;
        // Only the password endpoints get the brute-force budget. /me and /csrf run
        // on every page load, so counting them logged people out after a few reloads.
        if (path.equals("/api/auth/login") || path.equals("/api/auth/signup")) {
            capacity = AUTH_LIMIT;
            scope = "auth";
        } else if (path.equals("/api/rush")) {
            capacity = RUSH_LIMIT;
            scope = "rush";
        } else if (
            path.equals("/api/products") ||
            path.startsWith("/api/products/") ||
            path.startsWith("/api/product/")
        ) {
            capacity = CATALOG_LIMIT;
            scope = "catalog";
        }

        if (capacity != null) {
            // Scope is part of the key so the two budgets stay separate per client.
            String key = scope + ":" + resolveClientIp(request);
            if (!tryConsume(scope, key, capacity)) {
                // 1. Set Status and Content Type
                response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
                response.setContentType("application/json");

                // 2. Add the Retry-After Header
                response.setHeader("Retry-After", "60");

                // 3. Build a standardized JSON response matching our ApiErrorResponse
                Map<String, Object> errorDetails = new HashMap<>();
                errorDetails.put("timestamp", LocalDateTime.now().toString());
                errorDetails.put(
                    "status",
                    HttpStatus.TOO_MANY_REQUESTS.value()
                );
                errorDetails.put("error", "Too Many Requests");
                errorDetails.put(
                    "message",
                    "Rate limit exceeded. Please try again in 60 seconds."
                );
                errorDetails.put("path", path);

                // Write the JSON to the response
                response
                    .getWriter()
                    .write(objectMapper.writeValueAsString(errorDetails));
                return;
            }
        }

        filterChain.doFilter(request, response);
    }
}
