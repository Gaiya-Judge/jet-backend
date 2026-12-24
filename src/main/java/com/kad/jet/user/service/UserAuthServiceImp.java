package com.kad.jet.user.service;

import com.kad.jet.notification.event.AccountCreatedEvent;
import com.kad.jet.notification.event.AdminUpdateUserPasswordEvent;
import com.kad.jet.notification.event.PasswordChangedEvent;
import com.kad.jet.logging.ActionEventLogger;
import com.kad.jet.security.model.AuthSession;
import com.kad.jet.security.model.RefreshToken;
import com.kad.jet.security.repository.RefreshTokenRepository;
import com.kad.jet.security.service.AccessTokenRevocationService;
import com.kad.jet.security.service.AuthSessionService;
import com.kad.jet.security.service.JwtUtil;
import com.kad.jet.user.dto.*;
import com.kad.jet.user.mapper.UserMapper;
import com.kad.jet.user.model.UserRole;
import com.kad.jet.user.model._User;
import com.kad.jet.user.repository.UserRepository;
import com.kad.jet.user.utility.RoleChecker;
import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Date;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class UserAuthServiceImp implements UserAuthService{

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuthenticationManager authenticationManager;
    private final RefreshTokenRepository refreshTokenRepository;
    private final AccessTokenRevocationService accessTokenRevocationService;
    private final AuthSessionService authSessionService;
    private final ApplicationEventPublisher eventPublisher;
    private final AccountActivationService accountActivationService;

    @Transactional
    @Override
    public AuthResponse login(LoginRequest loginRequest) {


        Authentication authentication;
        try {
            authentication = authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(
                            loginRequest.getIdentifier(),
                            loginRequest.getPassword()
                    )
            );
        } catch (AuthenticationException exception) {
            ActionEventLogger.rejected("login", "LOGIN_REJECTED", null);
            throw exception;
        }

        if (!authentication.isAuthenticated()){
            ActionEventLogger.rejected("login", "LOGIN_REJECTED", null);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "bad login credentials");
        }

        _User user = (_User) authentication.getPrincipal();

        UUID sessionId = UUID.randomUUID();
        String accessToken = JwtUtil.generateAccessToken(user, sessionId);
        String refreshToken = JwtUtil.generateRefreshToken(user, sessionId);
        AuthSession session = authSessionService.create(
                sessionId, user,
                JwtUtil.extractExpiration(refreshToken).toInstant());

        RefreshToken refreshTokenEntity = RefreshToken
                .builder()
                .token(refreshToken)
                .user(user)
                .session(session)
                .expiresAt(JwtUtil.extractExpiration(refreshToken))
                .isRevoked(false)
                .build();

        refreshTokenRepository.save(refreshTokenEntity);

        ActionEventLogger.successAfterCommit("login", user.getId());
        return new AuthResponse(
                accessToken,
                refreshToken,
                user.getEmail(),
                user.getUserRole().name(),
                user.getId()
        );
    }


    @Transactional
    @Override
    public AuthResponse refreshToken(RefreshTokenRequest refreshTokenRequest) {
        try {
        if (refreshTokenRequest == null
                || refreshTokenRequest.getRefreshToken() == null
                || refreshTokenRequest.getRefreshToken().isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED, "Invalid refresh token");
        }
        String refreshToken = refreshTokenRequest.getRefreshToken();
        ValidatedToken claims = validateJwt(
                refreshToken, JwtUtil.TokenType.REFRESH,
                "Invalid refresh token");

        AuthSession session = authSessionService
                .findByIdForUpdate(claims.sessionId())
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.UNAUTHORIZED, "Invalid refresh token"));
        _User user = requireActiveSession(session, claims);

        RefreshToken tokenEntity = refreshTokenRepository
                .findByTokenForUpdate(refreshToken)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid refresh token"));

        if (Boolean.TRUE.equals(tokenEntity.getIsRevoked())
                || !user.getId().equals(tokenEntity.getUser().getId())
                || tokenEntity.getSession() == null
                || !session.getId().equals(tokenEntity.getSession().getId())
                || !tokenEntity.getExpiresAt().toInstant().isAfter(Instant.now())) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Token has been revoked. Please log in again.");
        }

        if (!user.isEnabled()) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Account is inactive");
        }

        if (!user.isAccountNonLocked()) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Account is banned");
        }

        tokenEntity.setIsRevoked(true);
        refreshTokenRepository.save(tokenEntity);

        String newAccessToken = JwtUtil.generateAccessToken(user, session.getId());
        String newRefreshToken = JwtUtil.generateRefreshToken(user, session.getId());
        Date newRefreshExpiration = JwtUtil.extractExpiration(newRefreshToken);

        RefreshToken newTokenEntity = RefreshToken.builder()
                .user(user)
                .session(session)
                .token(newRefreshToken)
                .expiresAt(newRefreshExpiration)
                .isRevoked(false)
                .build();

        refreshTokenRepository.save(newTokenEntity);
        authSessionService.extend(session, newRefreshExpiration.toInstant());

        ActionEventLogger.successAfterCommit("token_refresh", user.getId());
        return new AuthResponse(
                newAccessToken,
                newRefreshToken,
                user.getEmail(),
                user.getUserRole().name(),
                user.getId()
        );
        } catch (ResponseStatusException exception) {
            ActionEventLogger.rejected("token_refresh", "TOKEN_REFRESH_REJECTED", null);
            throw exception;
        }
    }

    @Transactional
    @Override
    public void logout(
            _User currentUser,
            String authorizationHeader,
            RefreshTokenRequest refreshTokenRequest) {
        try {
        if (currentUser == null || currentUser.getId() == null) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED, "Invalid access token");
        }

        String accessToken = bearerToken(authorizationHeader);
        ValidatedToken accessClaims = validateJwt(
                accessToken, JwtUtil.TokenType.ACCESS, "Invalid access token");
        requireTokenUser(accessClaims, currentUser, "Invalid access token");
        if (accessTokenRevocationService.isRevoked(accessClaims.jti())) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED, "Invalid access token");
        }

        if (refreshTokenRequest == null
                || refreshTokenRequest.getRefreshToken() == null
                || refreshTokenRequest.getRefreshToken().isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED, "Invalid refresh token");
        }

        String refreshToken = refreshTokenRequest.getRefreshToken();
        ValidatedToken refreshClaims = validateJwt(
                refreshToken, JwtUtil.TokenType.REFRESH,
                "Invalid refresh token");
        requireTokenUser(refreshClaims, currentUser, "Invalid refresh token");
        if (!accessClaims.sessionId().equals(refreshClaims.sessionId())) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED, "Invalid refresh token");
        }

        AuthSession session = authSessionService
                .findByIdForUpdate(accessClaims.sessionId())
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.UNAUTHORIZED, "Invalid access token"));
        requireActiveSession(session, accessClaims);

        RefreshToken tokenEntity = refreshTokenRepository
                .findByTokenForUpdate(refreshToken)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.UNAUTHORIZED, "Invalid refresh token"));
        if (!currentUser.getId().equals(tokenEntity.getUser().getId())
                || tokenEntity.getSession() == null
                || !session.getId().equals(tokenEntity.getSession().getId())) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED, "Invalid refresh token");
        }

        authSessionService.revoke(session);
        refreshTokenRepository.revokeAllBySessionId(session.getId());
        accessTokenRevocationService.revoke(
                accessClaims.jti(), accessClaims.expiresAt());
        ActionEventLogger.successAfterCommit("logout", currentUser.getId());
        } catch (ResponseStatusException exception) {
            ActionEventLogger.rejected("logout", "LOGOUT_REJECTED",
                    currentUser == null ? null : currentUser.getId());
            throw exception;
        }
    }

    private String bearerToken(String authorizationHeader) {
        if (authorizationHeader == null
                || !authorizationHeader.startsWith("Bearer ")
                || authorizationHeader.length() <= "Bearer ".length()) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED, "Invalid access token");
        }
        return authorizationHeader.substring("Bearer ".length());
    }

    private ValidatedToken validateJwt(
            String token,
            JwtUtil.TokenType expectedType,
            String errorMessage) {
        try {
            if (!JwtUtil.isTokenType(token, expectedType)
                    || JwtUtil.isTokenExpired(token)) {
                throw new IllegalArgumentException("Invalid JWT");
            }
            return new ValidatedToken(
                    JwtUtil.extractJti(token),
                    JwtUtil.extractSessionId(token),
                    JwtUtil.extractUserId(token),
                    JwtUtil.extractEmail(token),
                    JwtUtil.extractExpiration(token).toInstant());
        } catch (RuntimeException exception) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED, errorMessage);
        }
    }

    private void requireTokenUser(
            ValidatedToken claims,
            _User user,
            String errorMessage) {
        if (!user.getId().equals(claims.userId())
                || !user.getUsername().equals(claims.subject())) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED, errorMessage);
        }
    }

    private _User requireActiveSession(AuthSession session, ValidatedToken claims) {
        _User user = session.getUser();
        if (!session.getId().equals(claims.sessionId())
                || !user.getId().equals(claims.userId())
                || !user.getUsername().equals(claims.subject())
                || session.getRevokedAt() != null
                || !session.getExpiresAt().isAfter(Instant.now())) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED, "Invalid token session");
        }
        return user;
    }

    private record ValidatedToken(
            UUID jti,
            UUID sessionId,
            UUID userId,
            String subject,
            Instant expiresAt) {
    }

    @Transactional
    @Override
    public UserResponse userAccountCreation(_User currentUser, UsersAccountCreationRequest request) {
        try {
        //check if current user have permission
        if (!RoleChecker.hasAnyRole(currentUser, UserRole.IT_ADMIN, UserRole.SUPER_ADMIN)){
            throw new ResponseStatusException(currentUser == null ? HttpStatus.UNAUTHORIZED : HttpStatus.FORBIDDEN, "you are not allowed to perform this action");
        }

        if (request.getUserRole() == UserRole.STUDENT) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "student accounts must be created through the student account workflow");
        }

        if (request.getUserRole() == UserRole.HOD) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "HOD is an inactive role and cannot be assigned");
        }

        if (request.getUserRole() == UserRole.SUPER_ADMIN
                && currentUser.getUserRole() != UserRole.SUPER_ADMIN) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "only SUPER_ADMIN can create a SUPER_ADMIN account");
        }

        //check if account already exists
        boolean userExists = userRepository.existsByEmail(request.getEmail());

        if (userExists){
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "user with email already exists");
        }
        //create account
        _User newUserAccount = _User
                .builder()
                .userRole(request.getUserRole())
                .email(request.getEmail())
                .fullName(request.getFullName())
                .createdAt(LocalDateTime.now())
                .createdBy(currentUser)
                .password(accountActivationService.createPendingPasswordHash())
                .isActive(false)
                .isBanned(false)
                .build();

        _User saveNewUserAccount = userRepository.save(newUserAccount);
        accountActivationService.issueInitialActivation(saveNewUserAccount);

        //event publisher
        eventPublisher.publishEvent
                        (new AccountCreatedEvent
                                (saveNewUserAccount.getId(),
                                        currentUser.getId()));

        ActionEventLogger.successAfterCommit(
                "account_creation", currentUser.getId(), saveNewUserAccount.getId());
        //return response
        return UserMapper.toDto(saveNewUserAccount);
        } catch (ResponseStatusException exception) {
            ActionEventLogger.rejected("account_creation", "ACCOUNT_CREATION_REJECTED",
                    currentUser == null ? null : currentUser.getId());
            throw exception;
        }
    }

    @Override
    @Transactional
    public void banUser(_User currentUser, UUID userId) {
        try {

        if (!RoleChecker.hasAnyRole(currentUser,
                UserRole.IT_ADMIN, UserRole.SUPER_ADMIN)){
            throw new ResponseStatusException(
                    currentUser == null ? HttpStatus.UNAUTHORIZED : HttpStatus.FORBIDDEN,
                    "unauthorized request"
            );
        }

        _User target = userRepository.findById(userId)
                .orElseThrow(()-> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "target user not found"
                ));

        if (target.getUserRole() == UserRole.SUPER_ADMIN){
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "you can not ban admin user"
            );
        }

        if (target.getIsBanned()){
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "user already ban"
            );
        }

        target.setIsBanned(true);
        userRepository.save(target);
        ActionEventLogger.successAfterCommit("user_ban", currentUser.getId(), target.getId());
        } catch (ResponseStatusException exception) {
            ActionEventLogger.rejected("user_ban", "USER_BAN_REJECTED",
                    currentUser == null ? null : currentUser.getId(), userId);
            throw exception;
        }
    }

    @Override
    @Transactional
    public UserResponse unbanUser(_User currentUser, UUID userId) {
        try {
        if (!RoleChecker.hasAnyRole(currentUser,
                UserRole.IT_ADMIN, UserRole.SUPER_ADMIN)){
            throw new ResponseStatusException(
                    currentUser == null ? HttpStatus.UNAUTHORIZED : HttpStatus.FORBIDDEN,
                    "unauthorized request"
            );
        }

        _User target = userRepository.findById(userId)
                .orElseThrow(()-> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "target user not found"
                ));

        if (!target.getIsBanned()){
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "user not ban"
            );
        }

        target.setIsBanned(false);
        userRepository.save(target);

        ActionEventLogger.successAfterCommit("user_unban", currentUser.getId(), target.getId());
        return UserMapper.toDto(target);
        } catch (ResponseStatusException exception) {
            ActionEventLogger.rejected("user_unban", "USER_UNBAN_REJECTED",
                    currentUser == null ? null : currentUser.getId(), userId);
            throw exception;
        }
    }

    @Override
    @Transactional
    public void changePassword(ChangePasswordRequest passwordRequest, _User currentUser) {
        try {

        if (!passwordEncoder.matches(passwordRequest.getOldPassword(),
                currentUser.getPassword())){

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "old password incorrect"
            );
        }

        currentUser.setPassword(passwordEncoder.encode(passwordRequest.getNewPassword()));
        currentUser.setUpdateAt(LocalDateTime.now());

        userRepository.save(currentUser);

        eventPublisher
                .publishEvent
                        (new PasswordChangedEvent(currentUser.getId()));

        ActionEventLogger.successAfterCommit("password_change", currentUser.getId());
        } catch (ResponseStatusException exception) {
            ActionEventLogger.rejected("password_change", "PASSWORD_CHANGE_REJECTED",
                    currentUser == null ? null : currentUser.getId());
            throw exception;
        }
    }

    @Override
    @Transactional
    public UserResponse adminUpdateUserPassword(_User currentUser, UUID targetUserId, AdminResetPasswordRequest request) {
        try {

        if (!RoleChecker.hasAnyRole(currentUser, UserRole.SUPER_ADMIN,
                UserRole.IT_ADMIN)){
            throw new ResponseStatusException(
                    currentUser == null ? HttpStatus.UNAUTHORIZED : HttpStatus.FORBIDDEN,
                    "unauthorized request"
            );
        }

        _User targetUser = userRepository.findById(targetUserId)
                .orElseThrow(()-> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "target user not found"
                ));

        if (targetUser.getUserRole() == UserRole.SUPER_ADMIN
                && currentUser.getUserRole() != UserRole.SUPER_ADMIN){
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "only SUPER_ADMIN can reset a SUPER_ADMIN password"
            );
        }

        if (currentUser.getId().equals(targetUser.getId())){
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "use change password endpoint to change own password"
            );
        }

        targetUser.setPassword(passwordEncoder.encode(request.getNewPassword()));
        targetUser.setUpdateAt(LocalDateTime.now());

        userRepository.save(targetUser);

        eventPublisher.publishEvent(
                new AdminUpdateUserPasswordEvent(
                        targetUser.getId(),
                        currentUser.getId()
                )
        );

        ActionEventLogger.passwordResetAfterCommit(
                currentUser.getId(), targetUser.getId(), request.getReason());
        return UserMapper.toDto(targetUser);
        } catch (ResponseStatusException exception) {
            ActionEventLogger.rejected("password_reset", "PASSWORD_RESET_REJECTED",
                    currentUser == null ? null : currentUser.getId(), targetUserId);
            throw exception;
        }
    }


}
