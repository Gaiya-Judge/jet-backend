package com.kad.jet.user.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kad.jet.security.model.AuthSession;
import com.kad.jet.security.model.RefreshToken;
import com.kad.jet.security.model.RevokedAccessToken;
import com.kad.jet.security.repository.RefreshTokenRepository;
import com.kad.jet.security.repository.RevokedAccessTokenRepository;
import com.kad.jet.security.repository.AuthSessionRepository;
import com.kad.jet.security.service.AccessTokenRevocationService;
import com.kad.jet.security.service.AuthSessionService;
import com.kad.jet.security.service.JwtUtil;
import com.kad.jet.user.dto.RefreshTokenRequest;
import com.kad.jet.user.model.UserRole;
import com.kad.jet.user.model._User;
import com.kad.jet.user.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class LogoutIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private RefreshTokenRepository refreshTokenRepository;
    @Autowired private AuthSessionRepository authSessionRepository;
    @Autowired private RevokedAccessTokenRepository revokedAccessTokenRepository;
    @Autowired private AccessTokenRevocationService accessTokenRevocationService;
    @Autowired private AuthSessionService authSessionService;
    @Autowired private PlatformTransactionManager transactionManager;

    @Value("${jwt.secret}")
    private String jwtSecret;

    @Value("${jwt.expiration-ms}")
    private long accessTokenExpiration;

    @Value("${jwt.refresh-expiration-ms}")
    private long refreshTokenExpiration;

    private final List<UUID> fixtureUserIds = new ArrayList<>();
    private final List<UUID> fixtureAccessJtis = new ArrayList<>();
    private final List<UUID> fixtureSessionIds = new ArrayList<>();
    private final List<String> fixtureRefreshTokens = new ArrayList<>();

    @BeforeEach
    void configureJwtUtil() {
        JwtUtil util = new JwtUtil();
        util.setSecretKey(jwtSecret);
        util.setJwtAccessKeyExpiration(accessTokenExpiration);
        util.setJwtRefreshTokenKeyExpiration(refreshTokenExpiration);
    }

    @AfterEach
    void removeFixtures() {
        if (fixtureUserIds.isEmpty() && fixtureAccessJtis.isEmpty()
                && fixtureSessionIds.isEmpty()) {
            return;
        }

        new TransactionTemplate(transactionManager)
                .executeWithoutResult(status -> {
                    fixtureAccessJtis.forEach(
                            revokedAccessTokenRepository::deleteById);
                    fixtureRefreshTokens.forEach(token ->
                            refreshTokenRepository.findByToken(token)
                                    .ifPresent(refreshTokenRepository::delete));
                    fixtureSessionIds.forEach(authSessionRepository::deleteById);
                    fixtureUserIds.forEach(userRepository::deleteById);
                });
        fixtureUserIds.clear();
        fixtureAccessJtis.clear();
        fixtureSessionIds.clear();
        fixtureRefreshTokens.clear();
    }

    @Test
    void logoutRevokesBothTokensAndRejectsTheAccessTokenAfterward()
            throws Exception {
        TokenFixture fixture = createFixture();

        MvcResult logoutResult = submitLogout(fixture, fixture.refreshToken())
                .andExpect(status().isNoContent())
                .andReturn();

        assertTrue(logoutResult.getResponse().getContentAsString().isEmpty());
        assertTrue(refreshTokenRepository.findByToken(fixture.refreshToken())
                .orElseThrow().getIsRevoked());
        assertTrue(revokedAccessTokenRepository
                .existsById(JwtUtil.extractJti(fixture.accessToken())));

        MvcResult repeatedLogout = submitLogout(
                fixture, fixture.refreshToken())
                .andExpect(status().isUnauthorized())
                .andReturn();
        assertUnauthorizedError(repeatedLogout);
    }

    @Test
    void logoutRejectsRefreshTokenWithoutPersistedRecordAndKeepsAccessAndSessionActive()
            throws Exception {
        TokenFixture fixture = createFixture();
        RefreshToken persistedToken = refreshTokenRepository
                .findByToken(fixture.refreshToken())
                .orElseThrow();
        refreshTokenRepository.delete(persistedToken);
        refreshTokenRepository.flush();
        assertFalse(refreshTokenRepository
                .findByToken(fixture.refreshToken()).isPresent());

        submitLogout(fixture, fixture.refreshToken())
                .andExpect(status().isUnauthorized());

        assertFalse(revokedAccessTokenRepository
                .existsById(JwtUtil.extractJti(fixture.accessToken())));
        assertTrue(authSessionService.isActive(
                JwtUtil.extractSessionId(fixture.accessToken()),
                fixture.userId()));
        mockMvc.perform(get("/api/config")
                        .header("Authorization", "Bearer " + fixture.accessToken()))
                .andExpect(status().isForbidden());
    }

    @Test
    void logoutRejectsAnotherUsersRefreshTokenWithoutPartialRevocation()
            throws Exception {
        TokenFixture currentUser = createFixture();
        TokenFixture otherUser = createFixture();

        MvcResult result = submitLogout(currentUser, otherUser.refreshToken())
                .andExpect(status().isUnauthorized())
                .andReturn();

        assertEquals(401, objectMapper.readTree(
                result.getResponse().getContentAsString())
                .get("status").asInt());
        assertFalse(revokedAccessTokenRepository
                .existsById(JwtUtil.extractJti(currentUser.accessToken())));
        assertFalse(refreshTokenRepository.findByToken(otherUser.refreshToken())
                .orElseThrow().getIsRevoked());
    }

    @Test
    void logoutRejectsInvalidRefreshTokenWithoutRevokingAccess()
            throws Exception {
        TokenFixture fixture = createFixture();

        submitLogout(fixture, "not-a-signed-jwt")
                .andExpect(status().isUnauthorized());

        assertFalse(revokedAccessTokenRepository
                .existsById(JwtUtil.extractJti(fixture.accessToken())));
        assertFalse(refreshTokenRepository.findByToken(fixture.refreshToken())
                .orElseThrow().getIsRevoked());
    }

    @Test
    void logoutRejectsAccessTokenUsedAsRefreshToken()
            throws Exception {
        TokenFixture fixture = createFixture();

        submitLogout(fixture, fixture.accessToken())
                .andExpect(status().isUnauthorized());

        assertFalse(revokedAccessTokenRepository
                .existsById(JwtUtil.extractJti(fixture.accessToken())));
        assertFalse(refreshTokenRepository.findByToken(fixture.refreshToken())
                .orElseThrow().getIsRevoked());
    }

    @Test
    void expiredAccessRevocationsAreRemovedWithoutRemovingActiveEntries() {
        Instant now = Instant.now();
        UUID expiredJti = UUID.randomUUID();
        UUID activeJti = UUID.randomUUID();
        fixtureAccessJtis.add(expiredJti);
        fixtureAccessJtis.add(activeJti);
        revokedAccessTokenRepository.saveAll(List.of(
                RevokedAccessToken.builder()
                        .jti(expiredJti)
                        .expiresAt(now.minusSeconds(1))
                        .build(),
                RevokedAccessToken.builder()
                        .jti(activeJti)
                        .expiresAt(now.plusSeconds(60))
                        .build()));

        accessTokenRevocationService.deleteExpired(now);

        assertFalse(revokedAccessTokenRepository.existsById(expiredJti));
        assertTrue(revokedAccessTokenRepository.existsById(activeJti));
    }

    private ResultActions submitLogout(TokenFixture fixture, String refreshToken)
            throws Exception {
        RefreshTokenRequest request = new RefreshTokenRequest();
        request.setRefreshToken(refreshToken);
        return mockMvc.perform(post("/api/user/auth/logout")
                        .header("Authorization", "Bearer " + fixture.accessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)));
    }

    private void assertUnauthorizedError(MvcResult result) throws Exception {
        JsonNode response = objectMapper.readTree(
                result.getResponse().getContentAsString());
        assertEquals(401, response.get("status").asInt());
        assertEquals("unauthorized", response.get("error").asText());
        assertEquals("/api/user/auth/logout", response.get("path").asText());
    }

    private TokenFixture createFixture() {
        String email = "logout-" + UUID.randomUUID() + "@example.test";
        TokenFixture fixture = new TransactionTemplate(transactionManager)
                .execute(status -> {
                    _User user = userRepository.save(_User.builder()
                            .email(email)
                            .fullName("Logout Integration Test")
                            .password("unused-test-password")
                            .userRole(UserRole.STUDENT)
                            .isActive(true)
                            .isBanned(false)
                            .build());
                    UUID sessionId = UUID.randomUUID();
                    String accessToken = JwtUtil.generateAccessToken(
                            user, sessionId);
                    String refreshToken = JwtUtil.generateRefreshToken(
                            user, sessionId);
                    AuthSession session = authSessionRepository.save(
                            AuthSession.builder()
                                    .id(sessionId)
                                    .user(user)
                                    .expiresAt(JwtUtil.extractExpiration(
                                            refreshToken).toInstant())
                                    .build());
                    refreshTokenRepository.save(RefreshToken.builder()
                            .user(user)
                            .session(session)
                            .token(refreshToken)
                            .expiresAt(JwtUtil.extractExpiration(refreshToken))
                            .isRevoked(false)
                            .build());
                    return new TokenFixture(
                            user.getId(), accessToken, refreshToken);
                });

        if (fixture == null) {
            throw new IllegalStateException("Could not create logout test fixture");
        }
        fixtureUserIds.add(fixture.userId());
        fixtureAccessJtis.add(JwtUtil.extractJti(fixture.accessToken()));
        fixtureSessionIds.add(JwtUtil.extractSessionId(fixture.accessToken()));
        fixtureRefreshTokens.add(fixture.refreshToken());
        return fixture;
    }

    private record TokenFixture(
            UUID userId,
            String accessToken,
            String refreshToken) {
    }
}
