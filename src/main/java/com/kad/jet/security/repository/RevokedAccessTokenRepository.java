package com.kad.jet.security.repository;

import com.kad.jet.security.model.RevokedAccessToken;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.UUID;

@Repository
public interface RevokedAccessTokenRepository
        extends JpaRepository<RevokedAccessToken, UUID> {

    @Modifying
    @Query(
            value = """
                    INSERT INTO revoked_access_tokens (jti, expires_at)
                    VALUES (:jti, :expiresAt)
                    ON CONFLICT (jti) DO NOTHING
                    """,
            nativeQuery = true)
    int insertIfAbsent(
            @Param("jti") UUID jti,
            @Param("expiresAt") Instant expiresAt);

    void deleteByExpiresAtBefore(Instant now);
}
