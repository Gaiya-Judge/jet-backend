package com.kad.jet.user.service;

import com.kad.jet.security.model.RefreshToken;
import com.kad.jet.security.model.AuthSession;
import com.kad.jet.security.repository.RefreshTokenRepository;
import com.kad.jet.security.service.AccessTokenRevocationService;
import com.kad.jet.security.service.AuthSessionService;
import com.kad.jet.security.service.JwtUtil;
import com.kad.jet.user.dto.AuthResponse;
import com.kad.jet.user.dto.LoginRequest;
import com.kad.jet.user.dto.RefreshTokenRequest;
import com.kad.jet.user.dto.UsersAccountCreationRequest;
import com.kad.jet.user.model.UserRole;
import com.kad.jet.user.model._User;
import com.kad.jet.user.repository.UserRepository;
import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class UserAuthServiceImpTest {

    private static final String JWT_SECRET =
            "user-auth-token-type-test-secret-key-at-least-32-bytes";

    @Mock private UserRepository userRepository;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private AuthenticationManager authenticationManager;
    @Mock private RefreshTokenRepository refreshTokenRepository;
    @Mock private AccessTokenRevocationService accessTokenRevocationService;
    @Mock private AuthSessionService authSessionService;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private AccountActivationService accountActivationService;

    private UserAuthServiceImp service;
    private UUID sessionId;

    @BeforeEach
    void setUp() {
        sessionId = UUID.randomUUID();
        service = new UserAuthServiceImp(
                userRepository,
                passwordEncoder,
                authenticationManager,
                refreshTokenRepository,
                accessTokenRevocationService,
                authSessionService,
                eventPublisher,
                accountActivationService);
    }

    @Test
    void itAdminCannotCreateSuperAdmin() {
        _User actor = actor(UserRole.IT_ADMIN);

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.userAccountCreation(actor, request(UserRole.SUPER_ADMIN)));

        assertEquals(HttpStatus.FORBIDDEN, exception.getStatusCode());
        verifyNoInteractions(userRepository, passwordEncoder, eventPublisher);
    }

    @Test
    void authenticatedUserWithoutAccountCreationRoleIsForbidden() {
        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.userAccountCreation(actor(UserRole.REGISTRAR), request(UserRole.STUDENT)));

        assertEquals(HttpStatus.FORBIDDEN, exception.getStatusCode());
        verifyNoInteractions(userRepository, passwordEncoder, eventPublisher);
    }

    @Test
    void missingPrincipalRemainsUnauthorizedAtServiceBoundary() {
        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.userAccountCreation(null, request(UserRole.STUDENT)));

        assertEquals(HttpStatus.UNAUTHORIZED, exception.getStatusCode());
        verifyNoInteractions(userRepository, passwordEncoder, eventPublisher);
    }

    @Test
    void itAdminCanCreateOperationalAndItAdminAccounts() {
        _User actor = actor(UserRole.IT_ADMIN);
        when(userRepository.save(any(_User.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(accountActivationService.createPendingPasswordHash()).thenReturn("unusable-hash");
        for (UserRole role : new UserRole[]{
                UserRole.IT_ADMIN, UserRole.REGISTRAR, UserRole.DEAN,
                UserRole.BURSAR, UserRole.ACCOUNTANT}) {
            service.userAccountCreation(actor, request(role));
        }

        ArgumentCaptor<_User> users = ArgumentCaptor.forClass(_User.class);
        verify(userRepository, times(5)).save(users.capture());
        assertEquals(
                java.util.List.of(UserRole.IT_ADMIN, UserRole.REGISTRAR, UserRole.DEAN,
                        UserRole.BURSAR, UserRole.ACCOUNTANT),
                users.getAllValues().stream().map(_User::getUserRole).toList());
        assertTrue(users.getAllValues().stream().allMatch(user -> Boolean.FALSE.equals(user.getIsActive())));
        assertTrue(users.getAllValues().stream().allMatch(user -> "unusable-hash".equals(user.getPassword())));
        verify(accountActivationService, times(5)).issueInitialActivation(any(_User.class));
    }

    @Test
    void hodAccountCreationIsRejectedBeforePersistence() {
        for (UserRole actorRole : new UserRole[]{UserRole.IT_ADMIN, UserRole.SUPER_ADMIN}) {
            ResponseStatusException exception = assertThrows(
                    ResponseStatusException.class,
                    () -> service.userAccountCreation(
                            actor(actorRole), request(UserRole.HOD)));
            assertEquals(HttpStatus.BAD_REQUEST, exception.getStatusCode());
        }

        verifyNoInteractions(
                userRepository, passwordEncoder, eventPublisher, accountActivationService);
    }

    @Test
    void superAdminCanCreateSuperAdmin() {
        _User actor = actor(UserRole.SUPER_ADMIN);
        when(userRepository.save(any(_User.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(accountActivationService.createPendingPasswordHash()).thenReturn("unusable-hash");
        service.userAccountCreation(actor, request(UserRole.SUPER_ADMIN));

        verify(userRepository).save(argThat(user -> user.getUserRole() == UserRole.SUPER_ADMIN));
        verify(accountActivationService).issueInitialActivation(any(_User.class));
    }

    @Test
    void genericCreationRejectsStudentForBothAdminRoles() {
        for (UserRole actorRole : new UserRole[]{UserRole.IT_ADMIN, UserRole.SUPER_ADMIN}) {
            ResponseStatusException exception = assertThrows(
                    ResponseStatusException.class,
                    () -> service.userAccountCreation(actor(actorRole), request(UserRole.STUDENT)));
            assertEquals(HttpStatus.BAD_REQUEST, exception.getStatusCode());
        }

        verifyNoInteractions(userRepository, passwordEncoder, eventPublisher);
    }

    @Test
    void loginIssuesBothTokenTypesForOnePersistedSessionWithIndependentJtis() {
        _User user = actor(UserRole.STUDENT);
        configureJwt();
        Authentication authentication = mock(Authentication.class);
        when(authenticationManager.authenticate(any()))
                .thenReturn(authentication);
        when(authentication.isAuthenticated()).thenReturn(true);
        when(authentication.getPrincipal()).thenReturn(user);
        when(authSessionService.create(
                any(UUID.class), eq(user), any(Instant.class)))
                .thenAnswer(invocation -> activeSession(
                        user,
                        invocation.getArgument(0),
                        invocation.getArgument(2)));
        when(refreshTokenRepository.save(any(RefreshToken.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        AuthResponse response = service.login(
                new LoginRequest(user.getEmail(), "password"));

        UUID sessionId = JwtUtil.extractSessionId(response.token());
        assertEquals(JwtUtil.TokenType.ACCESS,
                JwtUtil.extractTokenType(response.token()));
        assertEquals(JwtUtil.TokenType.REFRESH,
                JwtUtil.extractTokenType(response.refreshToken()));
        assertEquals(sessionId,
                JwtUtil.extractSessionId(response.refreshToken()));
        assertNotEquals(JwtUtil.extractJti(response.token()),
                JwtUtil.extractJti(response.refreshToken()));
        verify(authSessionService).create(
                eq(sessionId), eq(user), any(Instant.class));
        verify(refreshTokenRepository).save(argThat(token ->
                sessionId.equals(token.getSession().getId())
                        && token.getToken().equals(response.refreshToken())));
    }

    @Test
    void refreshRejectsInactiveAccountWithoutChangingToken() {
        assertRefreshRejectedWithoutChangingToken(false, true, "Account is inactive");
    }

    @Test
    void refreshRejectsBannedAccountWithoutChangingToken() {
        assertRefreshRejectedWithoutChangingToken(true, false, "Account is banned");
    }

    @Test
    void activeUnbannedAccountRefreshRotatesTokenAndRevokesOldToken() {
        _User user = actor(UserRole.STUDENT);
        user.setIsActive(true);
        user.setIsBanned(false);
        configureJwt();
        String oldRefreshToken = JwtUtil.generateRefreshToken(user, sessionId);
        AuthSession session = activeSession(
                user, sessionId,
                JwtUtil.extractExpiration(oldRefreshToken).toInstant());
        when(authSessionService.findByIdForUpdate(sessionId))
                .thenReturn(Optional.of(session));
        RefreshToken storedToken = storedToken(
                user, false, oldRefreshToken, session);
        when(refreshTokenRepository.findByTokenForUpdate(oldRefreshToken))
                .thenReturn(Optional.of(storedToken));
        when(refreshTokenRepository.save(any(RefreshToken.class))).thenAnswer(invocation -> invocation.getArgument(0));

        AuthResponse response = service.refreshToken(
                refreshRequest(oldRefreshToken));

        assertEquals(JwtUtil.TokenType.ACCESS,
                JwtUtil.extractTokenType(response.token()));
        assertEquals(JwtUtil.TokenType.REFRESH,
                JwtUtil.extractTokenType(response.refreshToken()));
        assertEquals(sessionId, JwtUtil.extractSessionId(response.token()));
        assertEquals(sessionId, JwtUtil.extractSessionId(response.refreshToken()));
        assertNotEquals(JwtUtil.extractJti(oldRefreshToken),
                JwtUtil.extractJti(response.refreshToken()));
        assertNotEquals(JwtUtil.extractJti(response.token()),
                JwtUtil.extractJti(response.refreshToken()));
        assertTrue(storedToken.getIsRevoked());
        ArgumentCaptor<RefreshToken> tokens = ArgumentCaptor.forClass(RefreshToken.class);
        verify(refreshTokenRepository, times(2)).save(tokens.capture());
        assertSame(storedToken, tokens.getAllValues().get(0));
        assertEquals(response.refreshToken(),
                tokens.getAllValues().get(1).getToken());
        assertFalse(tokens.getAllValues().get(1).getIsRevoked());
        assertSame(session, tokens.getAllValues().get(1).getSession());
        verify(authSessionService).extend(
                session, JwtUtil.extractExpiration(response.refreshToken()).toInstant());
        verify(refreshTokenRepository).findByTokenForUpdate(oldRefreshToken);
    }

    @Test
    void refreshRejectsAccessTokenWithoutChangingStoredRefreshToken() {
        _User user = actor(UserRole.STUDENT);
        configureJwt();
        String accessToken = JwtUtil.generateAccessToken(user, sessionId);
        RefreshToken storedToken = storedToken(
                user, false, "stored-refresh", activeSession(
                        user, sessionId, Instant.now().plusSeconds(120)));

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.refreshToken(refreshRequest(accessToken)));

        assertEquals(HttpStatus.UNAUTHORIZED, exception.getStatusCode());
        assertFalse(storedToken.getIsRevoked());
        verifyNoInteractions(refreshTokenRepository);
    }

    @Test
    void refreshRejectsMissingAndUnsupportedTypesBeforeChangingStoredTokens() {
        _User user = actor(UserRole.STUDENT);
        configureJwt();
        RefreshToken storedToken = storedToken(user, false, "stored-refresh");
        String missingTypeToken = signedToken(user, false, null);
        String unsupportedTypeToken = signedToken(user, true, "BEARER");

        for (String token : new String[]{
                missingTypeToken, unsupportedTypeToken}) {
            ResponseStatusException exception = assertThrows(
                    ResponseStatusException.class,
                    () -> service.refreshToken(refreshRequest(token)));
            assertEquals(HttpStatus.UNAUTHORIZED, exception.getStatusCode());
        }

        assertFalse(storedToken.getIsRevoked());
        verifyNoInteractions(refreshTokenRepository);
    }

    @Test
    void refreshRejectsMissingAndMalformedJti() {
        _User user = actor(UserRole.STUDENT);
        configureJwt();
        String missingJti = signedToken(
                user, true, JwtUtil.TokenType.REFRESH.name(), null);
        String malformedJti = signedToken(
                user, true, JwtUtil.TokenType.REFRESH.name(), "not-a-uuid");

        for (String token : new String[]{missingJti, malformedJti}) {
            ResponseStatusException exception = assertThrows(
                    ResponseStatusException.class,
                    () -> service.refreshToken(refreshRequest(token)));
            assertEquals(HttpStatus.UNAUTHORIZED, exception.getStatusCode());
        }

        verifyNoInteractions(authSessionService, refreshTokenRepository);
    }

    @Test
    void refreshRejectsPreviouslyRevokedToken() {
        _User user = actor(UserRole.STUDENT);
        AuthSession session = activeSession(
                user, sessionId, Instant.now().plusSeconds(120));
        when(authSessionService.findByIdForUpdate(sessionId))
                .thenReturn(Optional.of(session));
        RefreshToken storedToken = storedToken(
                user, true, "valid-refresh", session);
        when(refreshTokenRepository.findByTokenForUpdate("valid-refresh"))
                .thenReturn(Optional.of(storedToken));

        try (MockedStatic<JwtUtil> jwt = mockStatic(JwtUtil.class)) {
            stubValidRefreshJwt(jwt, user);

            ResponseStatusException exception = assertThrows(
                    ResponseStatusException.class,
                    () -> service.refreshToken(refreshRequest()));
            assertEquals(HttpStatus.UNAUTHORIZED, exception.getStatusCode());
            jwt.verify(() -> JwtUtil.generateAccessToken(user, sessionId), never());
            jwt.verify(() -> JwtUtil.generateRefreshToken(user, sessionId), never());
        }

        verify(refreshTokenRepository).findByTokenForUpdate("valid-refresh");
        verify(refreshTokenRepository, never()).save(any());
    }

    @Test
    void logoutRevokesAccessAndMatchingRefreshToken() {
        _User user = actor(UserRole.STUDENT);
        configureJwt();
        String accessToken = JwtUtil.generateAccessToken(user, sessionId);
        String refreshToken = JwtUtil.generateRefreshToken(user, sessionId);
        AuthSession session = activeSession(
                user, sessionId,
                JwtUtil.extractExpiration(refreshToken).toInstant());
        when(authSessionService.findByIdForUpdate(sessionId))
                .thenReturn(Optional.of(session));
        RefreshToken storedToken = storedToken(
                user, false, refreshToken, session);
        when(refreshTokenRepository.findByTokenForUpdate(refreshToken))
                .thenReturn(Optional.of(storedToken));

        service.logout(user, "Bearer " + accessToken, refreshRequest(refreshToken));

        verify(authSessionService).revoke(session);
        verify(refreshTokenRepository).revokeAllBySessionId(sessionId);
        verify(refreshTokenRepository, never()).save(any());
        verify(accessTokenRevocationService).revoke(
                JwtUtil.extractJti(accessToken),
                JwtUtil.extractExpiration(accessToken).toInstant());
    }

    @Test
    void logoutRejectsAnotherUsersRefreshTokenWithoutRevokingEitherToken() {
        _User user = actor(UserRole.STUDENT);
        _User otherUser = actor(UserRole.STUDENT);
        configureJwt();
        String accessToken = JwtUtil.generateAccessToken(user, sessionId);
        String otherRefreshToken = JwtUtil.generateRefreshToken(
                otherUser, UUID.randomUUID());

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.logout(
                        user, "Bearer " + accessToken,
                        refreshRequest(otherRefreshToken)));

        assertEquals(HttpStatus.UNAUTHORIZED, exception.getStatusCode());
        verifyNoInteractions(refreshTokenRepository);
        verify(accessTokenRevocationService, never()).revoke(any(), any());
    }

    @Test
    void logoutRejectsInvalidRefreshTokenWithoutRevokingAccess() {
        _User user = actor(UserRole.STUDENT);
        configureJwt();
        String accessToken = JwtUtil.generateAccessToken(user, sessionId);

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.logout(
                        user, "Bearer " + accessToken,
                        refreshRequest("not-a-jwt")));

        assertEquals(HttpStatus.UNAUTHORIZED, exception.getStatusCode());
        verifyNoInteractions(refreshTokenRepository);
        verify(accessTokenRevocationService, never()).revoke(any(), any());
    }

    @Test
    void logoutRejectsAccessTokenAsRefreshToken() {
        _User user = actor(UserRole.STUDENT);
        configureJwt();
        String accessToken = JwtUtil.generateAccessToken(user, sessionId);

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.logout(
                        user, "Bearer " + accessToken,
                        refreshRequest(accessToken)));

        assertEquals(HttpStatus.UNAUTHORIZED, exception.getStatusCode());
        verifyNoInteractions(refreshTokenRepository);
        verify(accessTokenRevocationService, never()).revoke(any(), any());
    }

    @Test
    void logoutRejectsExpiredRefreshTokenWithoutRevokingAccess() {
        _User user = actor(UserRole.STUDENT);
        configureJwt();
        String accessToken = JwtUtil.generateAccessToken(user, sessionId);
        String expiredRefreshToken = JwtUtil.jwtBuilder(
                user, -60_000, JwtUtil.TokenType.REFRESH, sessionId);

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.logout(
                        user, "Bearer " + accessToken,
                        refreshRequest(expiredRefreshToken)));

        assertEquals(HttpStatus.UNAUTHORIZED, exception.getStatusCode());
        verifyNoInteractions(refreshTokenRepository);
        verify(accessTokenRevocationService, never()).revoke(any(), any());
    }

    @Test
    void logoutRejectsMissingPersistedRefreshRecordWithoutRevokingSessionOrAccessToken() {
        _User user = actor(UserRole.STUDENT);
        configureJwt();
        String accessToken = JwtUtil.generateAccessToken(user, sessionId);
        String refreshToken = JwtUtil.generateRefreshToken(user, sessionId);
        AuthSession session = activeSession(
                user, sessionId,
                JwtUtil.extractExpiration(refreshToken).toInstant());
        when(authSessionService.findByIdForUpdate(sessionId))
                .thenReturn(Optional.of(session));
        when(refreshTokenRepository.findByTokenForUpdate(refreshToken))
                .thenReturn(Optional.empty());

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.logout(
                        user, "Bearer " + accessToken,
                        refreshRequest(refreshToken)));

        assertEquals(HttpStatus.UNAUTHORIZED, exception.getStatusCode());
        assertNull(session.getRevokedAt());
        verify(authSessionService, never()).revoke(any());
        verify(refreshTokenRepository).findByTokenForUpdate(refreshToken);
        verify(refreshTokenRepository, never()).revokeAllBySessionId(any());
        verify(accessTokenRevocationService, never()).revoke(any(), any());
    }

    @Test
    void logoutRevokesSessionFamilyWhenPersistedRefreshRecordIsAlreadyRevoked() {
        _User user = actor(UserRole.STUDENT);
        configureJwt();
        String accessToken = JwtUtil.generateAccessToken(user, sessionId);
        String refreshToken = JwtUtil.generateRefreshToken(user, sessionId);
        AuthSession session = activeSession(
                user, sessionId,
                JwtUtil.extractExpiration(refreshToken).toInstant());
        RefreshToken alreadyRevoked = storedToken(
                user, true, refreshToken, session);
        when(authSessionService.findByIdForUpdate(sessionId))
                .thenReturn(Optional.of(session));
        when(refreshTokenRepository.findByTokenForUpdate(refreshToken))
                .thenReturn(Optional.of(alreadyRevoked));

        service.logout(
                user, "Bearer " + accessToken, refreshRequest(refreshToken));

        InOrder lockOrder = inOrder(authSessionService, refreshTokenRepository);
        lockOrder.verify(authSessionService).findByIdForUpdate(sessionId);
        lockOrder.verify(refreshTokenRepository)
                .findByTokenForUpdate(refreshToken);
        verify(authSessionService).revoke(session);
        verify(refreshTokenRepository).revokeAllBySessionId(sessionId);
        verify(accessTokenRevocationService).revoke(
                JwtUtil.extractJti(accessToken),
                JwtUtil.extractExpiration(accessToken).toInstant());
        verify(refreshTokenRepository, never()).save(any());
    }

    @Test
    void refreshRejectsUnknownSubmittedCredentialAsUnauthorized() {
        _User user = actor(UserRole.STUDENT);
        when(authSessionService.findByIdForUpdate(sessionId))
                .thenReturn(Optional.of(activeSession(
                        user, sessionId, Instant.now().plusSeconds(120))));
        when(refreshTokenRepository.findByTokenForUpdate("valid-refresh"))
                .thenReturn(Optional.empty());

        try (MockedStatic<JwtUtil> jwt = mockStatic(JwtUtil.class)) {
            stubValidRefreshJwt(jwt, user);

            ResponseStatusException exception = assertThrows(
                    ResponseStatusException.class,
                    () -> service.refreshToken(refreshRequest()));

            assertEquals(HttpStatus.UNAUTHORIZED, exception.getStatusCode());
            assertEquals("Invalid refresh token", exception.getReason());
        }

        verify(refreshTokenRepository).findByTokenForUpdate("valid-refresh");
        verify(refreshTokenRepository, never()).save(any());
    }

    private void assertRefreshRejectedWithoutChangingToken(
            boolean active,
            boolean unbanned,
            String expectedMessage) {
        _User user = actor(UserRole.STUDENT);
        user.setIsActive(active);
        user.setIsBanned(!unbanned);
        AuthSession session = activeSession(
                user, sessionId, Instant.now().plusSeconds(120));
        when(authSessionService.findByIdForUpdate(sessionId))
                .thenReturn(Optional.of(session));
        RefreshToken storedToken = storedToken(
                user, false, "valid-refresh", session);
        when(refreshTokenRepository.findByTokenForUpdate("valid-refresh"))
                .thenReturn(Optional.of(storedToken));

        try (MockedStatic<JwtUtil> jwt = mockStatic(JwtUtil.class)) {
            stubValidRefreshJwt(jwt, user);

            ResponseStatusException exception = assertThrows(
                    ResponseStatusException.class,
                    () -> service.refreshToken(refreshRequest()));

            assertEquals(HttpStatus.UNAUTHORIZED, exception.getStatusCode());
            assertTrue(exception.getReason().contains(expectedMessage));
            jwt.verify(() -> JwtUtil.generateAccessToken(user, sessionId), never());
            jwt.verify(() -> JwtUtil.generateRefreshToken(user, sessionId), never());
        }

        assertFalse(storedToken.getIsRevoked());
        verify(refreshTokenRepository).findByTokenForUpdate("valid-refresh");
        verify(refreshTokenRepository, never()).save(any());
    }

    private _User actor(UserRole role) {
        return _User.builder()
                .id(java.util.UUID.randomUUID())
                .email("actor@example.test")
                .fullName("Test Actor")
                .userRole(role)
                .password("existing")
                .isActive(true)
                .isBanned(false)
                .build();
    }

    private UsersAccountCreationRequest request(UserRole role) {
        return new UsersAccountCreationRequest(role, "new@example.test", "New User");
    }

    private RefreshTokenRequest refreshRequest() {
        return refreshRequest("valid-refresh");
    }

    private RefreshTokenRequest refreshRequest(String token) {
        RefreshTokenRequest request = new RefreshTokenRequest();
        request.setRefreshToken(token);
        return request;
    }

    private RefreshToken storedToken(_User user, boolean revoked) {
        return storedToken(
                user, revoked, "valid-refresh",
                activeSession(user, sessionId, Instant.now().plusSeconds(120)));
    }

    private RefreshToken storedToken(
            _User user,
            boolean revoked,
            String token) {
        return storedToken(
                user, revoked, token,
                activeSession(user, sessionId, Instant.now().plusSeconds(120)));
    }

    private RefreshToken storedToken(
            _User user,
            boolean revoked,
            String token,
            AuthSession session) {
        return RefreshToken.builder()
                .user(user)
                .session(session)
                .token(token)
                .expiresAt(new Date(System.currentTimeMillis() + 60_000))
                .isRevoked(revoked)
                .build();
    }

    private AuthSession activeSession(
            _User user, UUID id, Instant expiresAt) {
        return AuthSession.builder()
                .id(id)
                .user(user)
                .expiresAt(expiresAt)
                .build();
    }

    private void stubValidRefreshJwt(
            MockedStatic<JwtUtil> jwt, _User user) {
        jwt.when(() -> JwtUtil.extractEmail("valid-refresh"))
                .thenReturn(user.getEmail());
        jwt.when(() -> JwtUtil.extractJti("valid-refresh"))
                .thenReturn(UUID.randomUUID());
        jwt.when(() -> JwtUtil.extractSessionId("valid-refresh"))
                .thenReturn(sessionId);
        jwt.when(() -> JwtUtil.extractUserId("valid-refresh"))
                .thenReturn(user.getId());
        jwt.when(() -> JwtUtil.extractExpiration("valid-refresh"))
                .thenReturn(new Date(System.currentTimeMillis() + 60_000));
        jwt.when(() -> JwtUtil.isTokenExpired("valid-refresh"))
                .thenReturn(false);
        jwt.when(() -> JwtUtil.isTokenType(
                "valid-refresh", JwtUtil.TokenType.REFRESH))
                .thenReturn(true);
    }

    private void configureJwt() {
        JwtUtil util = new JwtUtil();
        util.setSecretKey(JWT_SECRET);
        util.setJwtAccessKeyExpiration(60_000);
        util.setJwtRefreshTokenKeyExpiration(120_000);
    }

    private String signedToken(
            _User user,
            boolean includeType,
            Object tokenType) {
        return signedToken(
                user, includeType, tokenType, UUID.randomUUID().toString());
    }

    private String signedToken(
            _User user,
            boolean includeType,
            Object tokenType,
            Object jti) {
        Date now = new Date();
        Map<String, Object> claims = new HashMap<>();
        claims.put("userId", user.getId().toString());
        claims.put("userAuthority", user.getAuthorities());
        claims.put("sessionId", sessionId.toString());
        if (jti != null) {
            claims.put("jti", jti);
        }
        if (includeType) {
            claims.put("tokenType", tokenType);
        }
        return Jwts.builder()
                .claims(claims)
                .subject(user.getUsername())
                .issuedAt(now)
                .expiration(new Date(now.getTime() + 60_000))
                .signWith(JwtUtil.getSigningKey(JWT_SECRET))
                .compact();
    }
}
