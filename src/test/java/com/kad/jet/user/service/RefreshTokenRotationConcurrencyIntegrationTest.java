package com.kad.jet.user.service;

import com.kad.jet.security.model.AuthSession;
import com.kad.jet.security.model.RefreshToken;
import com.kad.jet.security.repository.AuthSessionRepository;
import com.kad.jet.security.repository.RevokedAccessTokenRepository;
import com.kad.jet.security.repository.RefreshTokenRepository;
import com.kad.jet.security.service.AuthSessionService;
import com.kad.jet.security.service.JwtUtil;
import com.kad.jet.user.dto.AuthResponse;
import com.kad.jet.user.dto.RefreshTokenRequest;
import com.kad.jet.user.model.UserRole;
import com.kad.jet.user.model._User;
import com.kad.jet.user.repository.UserRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class RefreshTokenRotationConcurrencyIntegrationTest {

    @Autowired private UserAuthService userAuthService;
    @Autowired private UserRepository userRepository;
    @Autowired private RefreshTokenRepository refreshTokenRepository;
    @Autowired private AuthSessionRepository authSessionRepository;
    @Autowired private RevokedAccessTokenRepository revokedAccessTokenRepository;
    @MockitoSpyBean private AuthSessionService authSessionService;
    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private PlatformTransactionManager transactionManager;
    @PersistenceContext private EntityManager entityManager;


    @Value("${jwt.secret}")
    private String jwtSecret;

    @Value("${jwt.expiration-ms}")
    private long accessTokenExpiration;

    @Value("${jwt.refresh-expiration-ms}")
    private long refreshTokenExpiration;

    private UUID fixtureUserId;
    private final ThreadLocal<String> databaseApplicationName =
            new ThreadLocal<>();
    private final List<UUID> fixtureSessionIds = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final List<UUID> fixtureAccessJtis = new java.util.concurrent.CopyOnWriteArrayList<>();

    @BeforeEach
    void configureJwtUtil() {
        JwtUtil util = new JwtUtil();
        util.setSecretKey(jwtSecret);
        util.setJwtAccessKeyExpiration(accessTokenExpiration);
        util.setJwtRefreshTokenKeyExpiration(refreshTokenExpiration);
    }

    @AfterEach
    void removeFixture() {
        if (fixtureUserId == null) {
            return;
        }

        TransactionTemplate transaction =
                new TransactionTemplate(transactionManager);
        transaction.executeWithoutResult(status -> {
            List<RefreshToken> tokensForUser = refreshTokenRepository
                    .findAll().stream()
                    .filter(token -> token.getUser().getId()
                            .equals(fixtureUserId))
                    .toList();
            refreshTokenRepository.deleteAll(tokensForUser);
            fixtureAccessJtis.forEach(revokedAccessTokenRepository::deleteById);
            fixtureSessionIds.forEach(authSessionRepository::deleteById);
            userRepository.deleteById(fixtureUserId);
        });
        fixtureSessionIds.clear();
        fixtureAccessJtis.clear();
    }

    @Test
    void simultaneousRefreshRequestsRotateStoredTokenOnlyOnce()
            throws Exception {
        RefreshFixture fixture = createRefreshFixture();
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);

        try (var executor = Executors.newFixedThreadPool(2)) {
            Future<RefreshOutcome> first = executor.submit(
                    () -> refreshAtSameTime(fixture.token(), ready, start));
            Future<RefreshOutcome> second = executor.submit(
                    () -> refreshAtSameTime(fixture.token(), ready, start));

            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();

            List<RefreshOutcome> outcomes = List.of(
                    first.get(30, TimeUnit.SECONDS),
                    second.get(30, TimeUnit.SECONDS));
            assertEquals(1, outcomes.stream()
                    .filter(outcome -> outcome == RefreshOutcome.SUCCESS)
                    .count());
            assertEquals(1, outcomes.stream()
                    .filter(outcome -> outcome == RefreshOutcome.REJECTED)
                    .count());
        } finally {
            start.countDown();
        }

        RefreshToken oldToken = refreshTokenRepository
                .findByToken(fixture.token()).orElseThrow();
        assertTrue(oldToken.getIsRevoked());

        List<RefreshToken> tokensForUser = new TransactionTemplate(
                transactionManager).execute(status ->
                refreshTokenRepository.findAll().stream()
                        .filter(token -> token.getUser().getId()
                                .equals(fixture.userId()))
                        .toList());
        assertNotNull(tokensForUser);
        assertEquals(2, tokensForUser.size());
        assertEquals(1, tokensForUser.stream()
                .filter(token -> !token.getIsRevoked())
                .count());
    }

    @Test
    void refreshLockFirstThenLogoutRevokesReplacementAndOnlyItsSession()
            throws Exception {
        RefreshFixture fixture = createRefreshFixture();
        IndependentSession independent =
                createIndependentSession(fixture.userId());
        _User user = userRepository.findById(fixture.userId()).orElseThrow();
        CountDownLatch refreshLocked = new CountDownLatch(1);
        CountDownLatch releaseRefresh = new CountDownLatch(1);
        CountDownLatch logoutAttempted = new CountDownLatch(1);
        String refreshApplicationName = "refresh-first-" + UUID.randomUUID();
        String logoutApplicationName = "logout-second-" + UUID.randomUUID();
        holdSessionLockFor(
                refreshApplicationName, refreshLocked, releaseRefresh);

        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            Future<AuthResponse> refresh = executor.submit(() ->
                    runWithApplicationName(refreshApplicationName, () ->
                            userAuthService.refreshToken(
                                    refreshRequest(fixture.token()))));
            assertTrue(refreshLocked.await(10, TimeUnit.SECONDS));

            Future<?> logout = executor.submit(() -> {
                logoutAttempted.countDown();
                return runWithApplicationName(logoutApplicationName, () -> {
                    userAuthService.logout(
                            user,
                            "Bearer " + fixture.accessToken(),
                            refreshRequest(fixture.token()));
                    return null;
                });
            });
            assertTrue(logoutAttempted.await(10, TimeUnit.SECONDS));
            awaitDatabaseLockWait(logoutApplicationName, logout);

            releaseRefresh.countDown();
            AuthResponse replacement = refresh.get(30, TimeUnit.SECONDS);
            logout.get(30, TimeUnit.SECONDS);

            assertTrue(refreshTokenRepository
                    .findByToken(fixture.token()).orElseThrow()
                    .getIsRevoked());
            assertTrue(refreshTokenRepository
                    .findByToken(replacement.refreshToken()).orElseThrow()
                    .getIsRevoked());
            assertFalse(authSessionService.isActive(
                    fixture.sessionId(), fixture.userId()));
            assertTrue(authSessionService.isActive(
                    independent.sessionId(), fixture.userId()));
            assertUnauthorizedRefresh(replacement.refreshToken());

            mockMvc.perform(get("/api/config")
                            .header("Authorization",
                                    "Bearer " + fixture.accessToken()))
                    .andExpect(status().isUnauthorized());
            mockMvc.perform(get("/api/config")
                            .header("Authorization",
                                    "Bearer " + replacement.token()))
                    .andExpect(status().isUnauthorized());
            assertNotEquals(401, mockMvc.perform(get("/api/config")
                            .header("Authorization",
                                    "Bearer " + independent.accessToken()))
                    .andReturn().getResponse().getStatus());

            AuthSession persistedSession = new TransactionTemplate(
                    transactionManager).execute(status ->
                    authSessionRepository.findById(fixture.sessionId())
                            .orElseThrow());
            assertNotNull(persistedSession);
            assertNotNull(persistedSession.getRevokedAt());
        } finally {
            releaseRefresh.countDown();
        }
    }

    @Test
    void logoutLockFirstMakesWaitingRefreshFailWithoutReplacement()
            throws Exception {
        RefreshFixture fixture = createRefreshFixture();
        IndependentSession independent =
                createIndependentSession(fixture.userId());
        _User user = userRepository.findById(fixture.userId()).orElseThrow();
        CountDownLatch logoutLocked = new CountDownLatch(1);
        CountDownLatch releaseLogout = new CountDownLatch(1);
        CountDownLatch refreshAttempted = new CountDownLatch(1);
        String logoutApplicationName = "logout-first-" + UUID.randomUUID();
        String refreshApplicationName = "refresh-second-" + UUID.randomUUID();
        holdSessionLockFor(logoutApplicationName, logoutLocked, releaseLogout);

        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            Future<?> logout = executor.submit(() ->
                    runWithApplicationName(logoutApplicationName, () -> {
                        userAuthService.logout(
                                user,
                                "Bearer " + fixture.accessToken(),
                                refreshRequest(fixture.token()));
                        return null;
                    }));
            assertTrue(logoutLocked.await(10, TimeUnit.SECONDS));

            Future<Boolean> refresh = executor.submit(() -> {
                refreshAttempted.countDown();
                return runWithApplicationName(refreshApplicationName, () -> {
                    try {
                        userAuthService.refreshToken(
                                refreshRequest(fixture.token()));
                        return false;
                    } catch (ResponseStatusException exception) {
                        assertEquals(
                                HttpStatus.UNAUTHORIZED,
                                exception.getStatusCode());
                        return true;
                    }
                });
            });
            assertTrue(refreshAttempted.await(10, TimeUnit.SECONDS));
            awaitDatabaseLockWait(refreshApplicationName, refresh);

            releaseLogout.countDown();
            logout.get(30, TimeUnit.SECONDS);
            assertTrue(refresh.get(30, TimeUnit.SECONDS));

            List<RefreshToken> tokensForSession = refreshTokenRepository
                    .findAll().stream()
                    .filter(token -> token.getSession() != null
                            && token.getSession().getId()
                                    .equals(fixture.sessionId()))
                    .toList();
            assertEquals(1, tokensForSession.size());
            assertTrue(tokensForSession.get(0).getIsRevoked());
            assertFalse(authSessionService.isActive(
                    fixture.sessionId(), fixture.userId()));
            assertTrue(authSessionService.isActive(
                    independent.sessionId(), fixture.userId()));
            mockMvc.perform(get("/api/config")
                            .header("Authorization",
                                    "Bearer " + fixture.accessToken()))
                    .andExpect(status().isUnauthorized());
            assertNotEquals(401, mockMvc.perform(get("/api/config")
                            .header("Authorization",
                                    "Bearer " + independent.accessToken()))
                    .andReturn().getResponse().getStatus());
        } finally {
            releaseLogout.countDown();
        }
    }

    private RefreshFixture createRefreshFixture() {
        String email = "refresh-race-" + UUID.randomUUID() + "@example.test";
        TransactionTemplate transaction =
                new TransactionTemplate(transactionManager);
        RefreshFixture fixture = transaction.execute(status -> {
            _User user = userRepository.save(_User.builder()
                    .email(email)
                    .fullName("Refresh Token Concurrency Test")
                    .password("unused-test-password")
                    .userRole(UserRole.STUDENT)
                    .isActive(true)
                    .isBanned(false)
                    .build());
            UUID sessionId = UUID.randomUUID();
            String token = JwtUtil.generateRefreshToken(user, sessionId);
            String accessToken = JwtUtil.generateAccessToken(user, sessionId);
            AuthSession session = authSessionRepository.save(
                    AuthSession.builder()
                            .id(sessionId)
                            .user(user)
                            .expiresAt(JwtUtil.extractExpiration(token).toInstant())
                            .build());
            refreshTokenRepository.save(RefreshToken.builder()
                    .user(user)
                    .session(session)
                    .token(token)
                    .expiresAt(JwtUtil.extractExpiration(token))
                    .isRevoked(false)
                    .build());
            fixtureUserId = user.getId();
            fixtureSessionIds.add(sessionId);
            fixtureAccessJtis.add(JwtUtil.extractJti(accessToken));
            return new RefreshFixture(
                    user.getId(), sessionId, accessToken, token);
        });
        assertNotNull(fixture);
        return fixture;
    }

    private IndependentSession createIndependentSession(UUID userId) {
        IndependentSession independent = new TransactionTemplate(
                transactionManager).execute(status -> {
            _User user = userRepository.findById(userId).orElseThrow();
            UUID sessionId = UUID.randomUUID();
            String refreshToken = JwtUtil.generateRefreshToken(user, sessionId);
            String accessToken = JwtUtil.generateAccessToken(user, sessionId);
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
            fixtureSessionIds.add(sessionId);
            return new IndependentSession(sessionId, accessToken);
        });
        assertNotNull(independent);
        return independent;
    }

    private void holdSessionLockFor(
            String firstApplicationName,
            CountDownLatch lockAcquired,
            CountDownLatch releaseLock) {
        doAnswer(invocation -> {
            String applicationName = databaseApplicationName.get();
            if (applicationName != null) {
                entityManager.createNativeQuery(
                                "SELECT set_config('application_name', ?1, true)")
                        .setParameter(1, applicationName)
                        .getSingleResult();
            }

            Object result = invocation.callRealMethod();
            if (firstApplicationName.equals(applicationName)) {
                lockAcquired.countDown();
                awaitLatch(releaseLock);
            }
            return result;
        }).when(authSessionService).findByIdForUpdate(any(UUID.class));
    }

    private <T> T runWithApplicationName(
            String applicationName, Callable<T> operation) throws Exception {
        databaseApplicationName.set(applicationName);
        try {
            return operation.call();
        } finally {
            databaseApplicationName.remove();
        }
    }

    private void awaitDatabaseLockWait(
            String applicationName,
            Future<?> competingOperation) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            Boolean waitingForLock = jdbcTemplate.queryForObject(
                    "SELECT EXISTS (" +
                            "SELECT 1 FROM pg_stat_activity " +
                            "WHERE application_name = ? " +
                            "AND state = 'active' " +
                            "AND wait_event_type = 'Lock' " +
                            "AND query ILIKE '%auth_sessions%')",
                    Boolean.class,
                    applicationName);
            if (Boolean.TRUE.equals(waitingForLock)) {
                return;
            }
            if (competingOperation.isDone()) {
                throw new AssertionError(
                        "Competing auth-session operation completed without " +
                                "waiting for its database lock");
            }
            Thread.sleep(25);
        }
        throw new AssertionError(
                "Competing operation did not reach the auth-session lock");
    }

    private void assertUnauthorizedRefresh(String refreshToken) {
        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> userAuthService.refreshToken(
                        refreshRequest(refreshToken)));
        assertEquals(HttpStatus.UNAUTHORIZED, exception.getStatusCode());
    }

    private RefreshTokenRequest refreshRequest(String token) {
        RefreshTokenRequest request = new RefreshTokenRequest();
        request.setRefreshToken(token);
        return request;
    }

    private void awaitLatch(CountDownLatch latch) {
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException(
                        "Timed out waiting to release the auth-session lock");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(
                    "Interrupted while holding the auth-session lock",
                    exception);
        }
    }

    private RefreshOutcome refreshAtSameTime(
            String token,
            CountDownLatch ready,
            CountDownLatch start) throws InterruptedException {
        ready.countDown();
        if (!start.await(10, TimeUnit.SECONDS)) {
            throw new IllegalStateException(
                    "Timed out waiting to start concurrent refresh");
        }

        RefreshTokenRequest request = new RefreshTokenRequest();
        request.setRefreshToken(token);
        try {
            userAuthService.refreshToken(request);
            return RefreshOutcome.SUCCESS;
        } catch (ResponseStatusException exception) {
            if (exception.getStatusCode() != HttpStatus.UNAUTHORIZED) {
                throw exception;
            }
            return RefreshOutcome.REJECTED;
        }
    }

    private enum RefreshOutcome {
        SUCCESS,
        REJECTED
    }

    private record RefreshFixture(
            UUID userId,
            UUID sessionId,
            String accessToken,
            String token) {
    }

    private record IndependentSession(UUID sessionId, String accessToken) {
    }
}
