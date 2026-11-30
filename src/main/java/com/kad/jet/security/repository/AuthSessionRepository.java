package com.kad.jet.security.repository;

import com.kad.jet.security.model.AuthSession;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface AuthSessionRepository
        extends JpaRepository<AuthSession, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT session FROM AuthSession session WHERE session.id = :id")
    Optional<AuthSession> findByIdForUpdate(@Param("id") UUID id);

    boolean existsByIdAndUser_IdAndRevokedAtIsNullAndExpiresAtAfter(
            UUID id, UUID userId, Instant now);

    @Modifying
    @Query("""
            DELETE FROM AuthSession session
            WHERE session.expiresAt < :now
              AND NOT EXISTS (
                  SELECT token.id FROM RefreshToken token
                  WHERE token.session = session)
            """)
    int deleteExpiredWithoutRefreshTokens(@Param("now") Instant now);
}
