package com.anish.e_commerce.jwt;

import io.jsonwebtoken.*;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import javax.crypto.SecretKey;
import java.util.*;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
@Slf4j
public class JwtUtil {

    private final SecretKey signingKey;
    private final long expiration;

    public JwtUtil(
        @Value("${jwt.secret:}") String secret,
        @Value("${jwt.expiration}") long expiration,
        @Value("${jwt.allow-generated-secret:false}") boolean allowGeneratedSecret
    ) {
        if (secret == null || secret.trim().isEmpty() || secret.length() < 32) {
            // Each instance would make its own key and reject the others' logins.
            if (!allowGeneratedSecret) {
                throw new IllegalStateException("JWT_SECRET must be set to 32 characters or more");
            }
            log.warn(
                "⚠️ JWT secret is missing or too short. Using generated secure key for dev only!"
            );
            this.signingKey = Jwts.SIG.HS256.key().build();
        } else {
            this.signingKey = Keys.hmacShaKeyFor(
                secret.getBytes(StandardCharsets.UTF_8)
            );
        }
        this.expiration = expiration;
    }

    public String generateToken(String username, Set<String> roles) {
        Map<String, Object> claims = new HashMap<>();
        claims.put("roles", roles);

        return Jwts.builder()
            .subject(username)
            .claims(claims)
            .issuedAt(new Date())
            .expiration(new Date(System.currentTimeMillis() + expiration))
            .signWith(signingKey, Jwts.SIG.HS256)
            .compact();
    }

    public String extractUsername(String token) {
        return getClaims(token).getSubject();
    }

    public List<String> extractRoles(String token) {
        Object roles = getClaims(token).get("roles");
        if (roles instanceof List<?> list) {
            return list
                .stream()
                .map(Object::toString)
                .collect(Collectors.toList());
        }
        return List.of();
    }

    public boolean isTokenValid(String token) {
        try {
            getClaims(token);
            return true;
        } catch (JwtException | IllegalArgumentException e) {
            return false;
        }
    }

    private Claims getClaims(String token) {
        return Jwts.parser()
            .verifyWith(signingKey)
            .build()
            .parseSignedClaims(token)
            .getPayload();
    }
}
