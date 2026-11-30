package com.kad.jet.security.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(
        name = "revoked_access_tokens",
        indexes = @Index(
                name = "idx_revoked_access_tokens_expires_at",
                columnList = "expires_at"))
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RevokedAccessToken {

    @Id
    @Column(name = "jti", nullable = false, updatable = false)
    private UUID jti;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;
}
