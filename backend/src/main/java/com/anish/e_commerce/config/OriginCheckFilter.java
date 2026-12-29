package com.anish.e_commerce.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.Enumeration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.ForwardedHeaderFilter;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Turns away requests that did not come through CloudFront, which adds a secret
 * header. API Gateway has its own public address, and there a caller could forge
 * the client IP header the login limit relies on.
 *
 * <p>What passes is then treated as a request to the shop's public address, which
 * CloudFront sends as X-Forwarded-Host. Without that, Spring sees API Gateway's
 * address and takes the shop's own pages for another site (a CORS error).
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@ConditionalOnExpression("!'${app.origin-secret:}'.isEmpty()")
public class OriginCheckFilter extends OncePerRequestFilter {

    public static final String HEADER = "x-origin-secret";

    private static final String FORWARDED = "Forwarded";

    private final ForwardedHeaderFilter publicAddress = new ForwardedHeaderFilter();
    private final byte[] secret;

    public OriginCheckFilter(@Value("${app.origin-secret}") String secret) {
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    protected void doFilterInternal(
        HttpServletRequest request,
        HttpServletResponse response,
        FilterChain chain
    ) throws ServletException, IOException {
        String given = request.getHeader(HEADER);
        if (given == null || !MessageDigest.isEqual(given.getBytes(StandardCharsets.UTF_8), secret)) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            return;
        }
        publicAddress.doFilter(new EdgeRequest(request), response, chain);
    }

    /** Hides Forwarded: API Gateway puts its own address there, and Spring would prefer it. */
    private static class EdgeRequest extends HttpServletRequestWrapper {

        EdgeRequest(HttpServletRequest request) {
            super(request);
        }

        /** Lambda has no local address, and ForwardedHeaderFilter fails on null. */
        @Override
        public String getLocalAddr() {
            String address = super.getLocalAddr();
            return address == null ? "127.0.0.1" : address;
        }

        @Override
        public String getHeader(String name) {
            return FORWARDED.equalsIgnoreCase(name) ? null : super.getHeader(name);
        }

        @Override
        public Enumeration<String> getHeaders(String name) {
            return FORWARDED.equalsIgnoreCase(name)
                ? Collections.emptyEnumeration()
                : super.getHeaders(name);
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            return Collections.enumeration(
                Collections.list(super.getHeaderNames())
                    .stream()
                    .filter(name -> !FORWARDED.equalsIgnoreCase(name))
                    .toList()
            );
        }
    }
}
