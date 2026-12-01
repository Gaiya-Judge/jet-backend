package com.kad.jet.security.service;

import com.kad.jet.security.repository.RevokedAccessTokenRepository;
import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class AccessTokenRevocationService {

    private final RevokedAccessTokenRepository revokedAccessTokenRepository;

    public boolean isRevoked(UUID jti) {
        return revokedAccessTokenRepository.existsById(jti);
    }

    @Transactional
    public void revoke(UUID jti, Instant expiresAt) {
        revokedAccessTokenRepository.insertIfAbsent(jti, expiresAt);
    }

    @Transactional
    public void deleteExpired(Instant now) {
        revokedAccessTokenRepository.deleteByExpiresAtBefore(now);
    }
}
