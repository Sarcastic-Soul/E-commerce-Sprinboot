package com.anish.e_commerce.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import com.anish.e_commerce.config.TransactionRetrier;
import com.anish.e_commerce.model.RefreshToken;
import com.anish.e_commerce.repo.RefreshTokenRepo;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;

@ExtendWith(MockitoExtension.class)
class RefreshTokenServiceTest {

    private static final long DURATION_MS = 604_800_000L; // 7 days

    @Mock
    private RefreshTokenRepo refreshTokenRepo;

    private RefreshTokenService refreshTokenService;

    @BeforeEach
    void setUp() {
        refreshTokenService = new RefreshTokenService(
            refreshTokenRepo,
            new TransactionRetrier(mock(PlatformTransactionManager.class)),
            DURATION_MS
        );
    }

    private RefreshToken stored(String raw, Instant expiresAt, Instant rotatedAt) {
        RefreshToken token = RefreshToken.builder()
            .tokenHash(RefreshTokenService.hash(raw))
            .familyId("family-1")
            .userId(3L)
            .expiresAt(expiresAt)
            .rotatedAt(rotatedAt)
            .build();
        when(refreshTokenRepo.findById(token.getTokenHash())).thenReturn(Optional.of(token));
        return token;
    }

    @Test
    void createRefreshToken_StoresOnlyTheHashWithTheConfiguredExpiry() {
        Instant before = Instant.now();

        String raw = refreshTokenService.createRefreshToken(7L);

        ArgumentCaptor<RefreshToken> captor = ArgumentCaptor.forClass(RefreshToken.class);
        verify(refreshTokenRepo, times(1)).save(captor.capture());
        RefreshToken saved = captor.getValue();
        assertEquals(7L, saved.getUserId());
        assertEquals(RefreshTokenService.hash(raw), saved.getTokenHash());
        assertNotEquals(raw, saved.getTokenHash());
        Instant expected = before.plusMillis(DURATION_MS);
        assertTrue(Duration.between(expected, saved.getExpiresAt()).abs().toSeconds() < 5);
    }

    @Test
    void createRefreshToken_GeneratesDistinctTokensPerCall() {
        assertNotEquals(
            refreshTokenService.createRefreshToken(1L),
            refreshTokenService.createRefreshToken(1L)
        );
    }

    @Test
    void rotate_SwapsAValidTokenAndKeepsTheSessionsEndTime() {
        Instant sessionEnd = Instant.now().plusSeconds(60);
        RefreshToken current = stored("abc", sessionEnd, null);

        var rotated = refreshTokenService.rotate("abc").orElseThrow();

        assertEquals(3L, rotated.userId());
        assertNotEquals("abc", rotated.token());
        assertNotNull(current.getRotatedAt());
        verify(refreshTokenRepo).save(argThat(t ->
            t.getTokenHash().equals(RefreshTokenService.hash(rotated.token())) &&
            t.getFamilyId().equals("family-1") &&
            t.getExpiresAt().equals(sessionEnd)
        ));
    }

    @Test
    void rotate_AllowsTheSameTokenAgainForAMoment() {
        stored("abc", Instant.now().plusSeconds(60), Instant.now().minusSeconds(2));

        assertTrue(refreshTokenService.rotate("abc").isPresent());
        verify(refreshTokenRepo, never()).deleteByFamilyId(anyString());
    }

    @Test
    void rotate_EndsTheSessionWhenAnOldTokenComesBack() {
        stored("abc", Instant.now().plusSeconds(600), Instant.now().minusSeconds(120));

        assertTrue(refreshTokenService.rotate("abc").isEmpty());
        verify(refreshTokenRepo).deleteByFamilyId("family-1");
        verify(refreshTokenRepo, never()).save(any());
    }

    @Test
    void rotate_RejectsAnUnknownToken() {
        when(refreshTokenRepo.findById(anyString())).thenReturn(Optional.empty());

        assertTrue(refreshTokenService.rotate("gone").isEmpty());
        verify(refreshTokenRepo, never()).save(any());
    }

    @Test
    void rotate_DeletesAnExpiredToken() {
        RefreshToken expired = stored("old", Instant.now().minusSeconds(1), null);

        assertTrue(refreshTokenService.rotate("old").isEmpty());
        verify(refreshTokenRepo).delete(expired);
        verify(refreshTokenRepo, never()).save(any());
    }

    @Test
    void deleteByToken_EndsTheWholeSession() {
        stored("abc", Instant.now().plusSeconds(60), null);

        refreshTokenService.deleteByToken("abc");
        verify(refreshTokenRepo, times(1)).deleteByFamilyId("family-1");
    }

    @Test
    void deleteByUserId_DeletesEveryTokenOfThatUser() {
        refreshTokenService.deleteByUserId(5L);
        verify(refreshTokenRepo, times(1)).deleteByUserId(5L);
    }

    @Test
    void deleteExpired_DelegatesWithCurrentTime() {
        when(refreshTokenRepo.deleteExpired(any())).thenReturn(4);
        assertEquals(4, refreshTokenService.deleteExpired());
    }
}
