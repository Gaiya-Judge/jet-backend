package com.kad.jet.logging;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.regex.Pattern;

public final class SafeLog {

    private static final String REDACTED = "[redacted]";
    private static final Pattern DATABASE_KEY_VALUE =
            Pattern.compile("(?i)\\bKey\\s*\\(([^)]*)\\)\\s*=\\s*\\(([^)]*)\\)");
    private static final Pattern SECRET_ASSIGNMENT =
            Pattern.compile("(?i)\\b(password|token|api[-_ ]?key|key|secret|authorization)\\s*[:=]\\s*(?:(?:Bearer|Basic)\\s+)?(?:\"[^\"]*\"|'[^']*'|[^\\s,;]+)");
    private static final Pattern URL =
            Pattern.compile("(?i)https?://[^\\s]+");
    private static final Pattern EMAIL =
            Pattern.compile("(?i)\\b[\\w.%+-]+@[\\w.-]+\\.[a-z]{2,}\\b");
    private static final Pattern JWT =
            Pattern.compile("\\beyJ[A-Za-z0-9_-]*\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\b");

    private SafeLog() {
    }

    public static String sanitize(String message) {
        if (message == null) {
            return null;
        }
        String sanitized = DATABASE_KEY_VALUE.matcher(message)
                .replaceAll("Key ($1)=(" + REDACTED + ")");
        sanitized = SECRET_ASSIGNMENT.matcher(sanitized)
                .replaceAll("$1=" + REDACTED);
        sanitized = URL.matcher(sanitized).replaceAll("[redacted-link]");
        sanitized = EMAIL.matcher(sanitized).replaceAll("[redacted-email]");
        return JWT.matcher(sanitized).replaceAll("[redacted-token]");
    }

    public static Throwable sanitize(Throwable throwable) {
        if (throwable == null) {
            return null;
        }
        return copy(throwable, new IdentityHashMap<>());
    }

    public static String configValue(String key, String value) {
        if (key != null && key.toLowerCase(Locale.ROOT).matches(".*(secret|password|token|key).*")) {
            return REDACTED;
        }
        return sanitize(value);
    }

    private static Throwable copy(
            Throwable original,
            IdentityHashMap<Throwable, Throwable> copies) {
        Throwable existing = copies.get(original);
        if (existing != null) {
            return existing;
        }

        String message = sanitize(original.getMessage());
        Throwable copiedCause = original.getCause() == null
                ? null : copy(original.getCause(), copies);
        Throwable result = instantiate(original.getClass(), message, copiedCause);
        if (result == null) {
            result = new SanitizedThrowable(
                    original.getClass().getName(), message, copiedCause);
        }
        copies.put(original, result);
        result.setStackTrace(original.getStackTrace());
        for (Throwable suppressed : original.getSuppressed()) {
            result.addSuppressed(copy(suppressed, copies));
        }
        return result;
    }

    private static Throwable instantiate(
            Class<? extends Throwable> type,
            String message,
            Throwable cause) {
        try {
            Constructor<? extends Throwable> constructor =
                    type.getDeclaredConstructor(String.class, Throwable.class);
            constructor.setAccessible(true);
            return constructor.newInstance(message, cause);
        } catch (NoSuchMethodException | InstantiationException | IllegalAccessException
                 | InvocationTargetException | RuntimeException ignored) {
            try {
                Constructor<? extends Throwable> constructor =
                        type.getDeclaredConstructor(String.class);
                constructor.setAccessible(true);
                Throwable copy = constructor.newInstance(message);
                if (cause != null) {
                    copy.initCause(cause);
                }
                return copy;
            } catch (NoSuchMethodException | InstantiationException | IllegalAccessException
                     | InvocationTargetException | RuntimeException ignoredAgain) {
                return null;
            }
        }
    }

    private static final class SanitizedThrowable extends Throwable {
        private final String originalClassName;

        private SanitizedThrowable(String originalClassName, String message, Throwable cause) {
            super(message, cause);
            this.originalClassName = originalClassName;
        }

        @Override
        public String toString() {
            String message = getLocalizedMessage();
            return message == null
                    ? originalClassName
                    : originalClassName + ": " + message;
        }
    }
}
