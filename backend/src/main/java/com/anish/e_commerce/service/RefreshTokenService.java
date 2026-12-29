package com.anish.e_commerce.service;

import com.anish.e_commerce.config.TransactionRetrier;
import com.anish.e_commerce.model.RefreshToken;
import com.anish.e_commerce.repo.RefreshTokenRepo;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
@Slf4j
public class RefreshTokenService {

    /**
     * A just-replaced token still works this long: two tabs, or a retry after a lost
     * response, can send the same one twice without being a thief.
     */
    static final Duration REUSE_GRACE = Duration.ofSeconds(30);

    private static final SecureRandom RANDOM = new SecureRandom();

    private final RefreshTokenRepo refreshTokenRepo;
    private final TransactionRetrier transactions;
    private final long refreshTokenDurationMs;

    /** The new raw token (for the cookie only, never stored) and whose it is. */
    public record Rotated(Long userId, String token) {}

    public RefreshTokenService(
            RefreshTokenRepo refreshTokenRepo,
            TransactionRetrier transactions,
            @Value("${jwt.refresh.expiration}") long refreshTokenDurationMs) {
        this.refreshTokenRepo = refreshTokenRepo;
        this.transactions = transactions;
        this.refreshTokenDurationMs = refreshTokenDurationMs;
    }

    /** Starts a new login session and returns its raw token. */
    public String createRefreshToken(Long userId) {
        return issue(
            userId,
            UUID.randomUUID().toString(),
            Instant.now().plusMillis(refreshTokenDurationMs)
        );
    }

    /**
     * Swaps a token for a new one. Empty if it is unknown, expired, or was already
     * swapped a while ago; that last case means two parties hold it, so the whole
     * session is ended. The new token keeps the session's original end time.
     */
    public Optional<Rotated> rotate(String rawToken) {
        return transactions.call(() -> {
            RefreshToken current = refreshTokenRepo.findById(hash(rawToken)).orElse(null);
            if (current == null) return Optional.empty();
            if (current.isExpired()) {
                refreshTokenRepo.delete(current);
                return Optional.empty();
            }

            Instant now = Instant.now();
            if (current.getRotatedAt() == null) {
                current.setRotatedAt(now);
                refreshTokenRepo.save(current);
            } else if (current.getRotatedAt().plus(REUSE_GRACE).isBefore(now)) {
                log.warn("Old refresh token reused; ending that session of user {}", current.getUserId());
                refreshTokenRepo.deleteByFamilyId(current.getFamilyId());
                return Optional.empty();
            }
            String next = issue(current.getUserId(), current.getFamilyId(), current.getExpiresAt());
            return Optional.of(new Rotated(current.getUserId(), next));
        });
    }

    public void deleteByUserId(Long userId) {
        refreshTokenRepo.deleteByUserId(userId);
    }

    /** Logout: ends the whole session this token belongs to. */
    public void deleteByToken(String rawToken) {
        refreshTokenRepo
            .findById(hash(rawToken))
            .ifPresent(token -> refreshTokenRepo.deleteByFamilyId(token.getFamilyId()));
    }

    /**
     * Removes tokens past their expiry; returns how many were deleted. Runs daily
     * on a long-running server; on serverless the cleanup endpoint calls it.
     */
    @Scheduled(cron = "0 30 3 * * *")
    public int deleteExpired() {
        return refreshTokenRepo.deleteExpired(Instant.now());
    }

    private String issue(Long userId, String familyId, Instant expiresAt) {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        refreshTokenRepo.save(
            RefreshToken.builder()
                .tokenHash(hash(raw))
                .familyId(familyId)
                .userId(userId)
                .expiresAt(expiresAt)
                .build()
        );
        return raw;
    }

    // Plain SHA-256 is enough: the input is 256 random bits, not a guessable password.
    static String hash(String rawToken) {
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(
                sha256.digest(rawToken.getBytes(StandardCharsets.UTF_8))
            );
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by every JVM", e);
        }
    }
}
