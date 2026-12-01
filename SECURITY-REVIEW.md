# Task 27 Security Review Findings

Read-only source review of the current worktree. Scope: JWT expiration enforcement and access-token user/session identity consistency.

| # | Severity | File | Lines | Finding | Confidence |
|---|----------|------|-------|---------|------------|
| 1 | HIGH | `src/main/java/com/kad/jet/security/service/JwtFilter.java` | 54–60, 74–84 | The filter validates the session against the JWT `userId`, then loads the principal by JWT subject/email. It does not compare the loaded user's ID with the JWT `userId`. A correctly signed token with a subject for one user and a live session/user ID for another can authenticate the subject user. `JwtUtil.isTokenValid` checks username and expiration, not user ID (`JwtUtil.java:188–193`). | 9/10 |
| 2 | MEDIUM | `src/main/java/com/kad/jet/security/service/JwtUtil.java` | 96–103, 178–193; `JwtFilter.java:84–87` | Signed-claims parsing verifies signatures and rejects present expired `exp` claims, but does not require `exp`. Missing expiration yields null; `isTokenExpired` dereferences it, causing `NullPointerException`. The access-token filter catches only `JwtException` and `IllegalArgumentException`, so this failure is not converted to its 401 response. Generated access and refresh tokens include an expiration, but validation does not explicitly require the claim. | 9/10 |

## Evidence excerpts

### Identity consistency

`src/main/java/com/kad/jet/security/service/JwtFilter.java`:

```java
UUID jti = JwtUtil.extractJti(jwt);
UUID sessionId = JwtUtil.extractSessionId(jwt);
UUID userId = JwtUtil.extractUserId(jwt);
if (accessTokenRevocationService.isRevoked(jti)
        || !authSessionService.isActive(sessionId, userId)) {
```

```java
user = (_User) customUserDetails.loadUserByUsername(email);
...
tokenValid = JwtUtil.isTokenValid(jwt, user);
```

`src/main/java/com/kad/jet/security/service/JwtUtil.java`:

```java
return email.equals(user.getUsername()) && !isTokenExpired(token);
```

The reviewed refresh-token validation compares session ID, user ID, and subject; it does not add that check to access-token authentication.

### Expiration

`src/main/java/com/kad/jet/security/service/JwtUtil.java`:

```java
public static Date extractExpiration(String token){
    return extractClaim(token, Claims::getExpiration);
}

public static boolean isTokenExpired(String token){
    return extractExpiration(token).before(new Date());
}
```

`src/main/java/com/kad/jet/security/service/JwtFilter.java`:

```java
} catch (JwtException | IllegalArgumentException e) {
    writeInvalidTokenResponse(request, response, e);
    return;
}
```

## Classifications

- Identity consistency: **DEFECT**
- Missing-expiration handling: **DEFECT**
