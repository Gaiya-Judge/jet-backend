package com.kad.jet.logging;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SafeLogTest {

    @Test
    void sanitizesSensitiveValuesInMessages() {
        String result = SafeLog.sanitize(
                "user=person@example.com url=https://example.test/activate?token=abc "
                        + "password='my password' jwt=eyJhbGci.eyJzdWIi.signature "
                        + "key=private-key duplicate Key (email)=(person@example.com)");

        assertFalse(result.contains("person@example.com"));
        assertFalse(result.contains("https://"));
        assertFalse(result.contains("my password"));
        assertFalse(result.contains("eyJ"));
        assertFalse(result.contains("private-key"));
        assertTrue(result.contains("password=[redacted]"));
        assertTrue(result.contains("Key (email)=([redacted])"));
        assertEquals("[redacted]", SafeLog.configValue("brevo-api-key", "real-key"));
        assertEquals("[redacted]", SafeLog.configValue("db.password", "real-password"));
    }

    @Test
    void preservesThrowableTypesStackAndCauseChainWithSanitizedMessages() {
        IllegalStateException cause =
                new IllegalStateException("token=inner-secret for person@example.com");
        IllegalArgumentException original =
                new IllegalArgumentException("failed for https://example.test/path", cause);
        StackTraceElement[] stackTrace = original.getStackTrace();

        Throwable sanitized = SafeLog.sanitize(original);

        assertInstanceOf(IllegalArgumentException.class, sanitized);
        assertEquals(stackTrace[0], sanitized.getStackTrace()[0]);
        assertTrue(sanitized.getMessage().contains("[redacted-link]"));
        assertFalse(sanitized.getMessage().contains("https://"));
        assertInstanceOf(IllegalStateException.class, sanitized.getCause());
        assertTrue(sanitized.getCause().getMessage().contains("token=[redacted]"));
        assertFalse(sanitized.getCause().getMessage().contains("inner-secret"));
        assertTrue(sanitized.getCause().getMessage().contains("[redacted-email]"));
    }
}
