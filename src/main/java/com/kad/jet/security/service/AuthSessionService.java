package com.kad.jet.security.service;

import com.kad.jet.security.model.AuthSession;
import com.kad.jet.security.repository.AuthSessionRepository;
import com.kad.jet.user.model._User;
import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class AuthSessionService {

    private final AuthSessionRepository authSessionRepository;

    @Transactional
    public AuthSession create(UUID id, _User user, Instant expiresAt) {
        return authSessionRepository.save(AuthSession.builder()
                .id(id)
                .user(user)
                .expiresAt(expiresAt)
                .build());
    }

    @Transactional
    public Optional<AuthSession> findByIdForUpdate(UUID id) {
        return authSessionRepository.findByIdForUpdate(id);
    }

    public boolean isActive(UUID id, UUID userId) {
        return authSessionRepository
                .existsByIdAndUser_IdAndRevokedAtIsNullAndExpiresAtAfter(
                        id, userId, Instant.now());
    }

    @Transactional
    public void extend(AuthSession session, Instant expiresAt) {
        session.setExpiresAt(expiresAt);
        authSessionRepository.save(session);
    }

    @Transactional
    public void revoke(AuthSession session) {
        if (session.getRevokedAt() == null) {
            session.setRevokedAt(Instant.now());
            authSessionRepository.save(session);
        }
    }

    @Transactional
    public void deleteExpired(Instant now) {
        authSessionRepository.deleteExpiredWithoutRefreshTokens(now);
    }
}
