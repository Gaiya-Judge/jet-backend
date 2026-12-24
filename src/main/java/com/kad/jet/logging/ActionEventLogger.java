package com.kad.jet.logging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.UUID;

public final class ActionEventLogger {

    private static final Logger LOGGER = LoggerFactory.getLogger(ActionEventLogger.class);

    private ActionEventLogger() {
    }

    public static void successAfterCommit(String action, UUID userId) {
        afterCommit(() -> LOGGER.info(
                "action={} outcome=success userId={}", action, userId));
    }

    public static void successAfterCommit(String action, UUID actorId, UUID targetId) {
        afterCommit(() -> LOGGER.info(
                "action={} outcome=success actorId={} targetId={}", action, actorId, targetId));
    }

    public static void rejected(String action, String reasonCode, UUID userId) {
        LOGGER.warn("action={} outcome=rejected reasonCode={} userId={}",
                action, reasonCode, userId);
    }

    public static void rejected(String action, String reasonCode, UUID actorId, UUID targetId) {
        LOGGER.warn("action={} outcome=rejected reasonCode={} actorId={} targetId={}",
                action, reasonCode, actorId, targetId);
    }

    public static void emailAttempt(UUID outboxId) {
        LOGGER.info("action=email_send_attempt outboxId={}", outboxId);
    }

    public static void emailEventAfterCommit(
            String event, UUID outboxId, String errorCode, boolean rejected) {
        afterCommit(() -> {
            if (rejected) {
                LOGGER.warn("action=email_{} outboxId={} errorCode={}",
                        event, outboxId, errorCode);
            } else {
                LOGGER.info("action=email_{} outboxId={} errorCode={}",
                        event, outboxId, errorCode);
            }
        });
    }

    public static void emailFailureAfterCommit(
            UUID outboxId,
            String errorCode,
            boolean permanent,
            int attemptNumber,
            boolean willRetry) {
        afterCommit(() -> LOGGER.warn(
                "action=email_failed outboxId={} errorCode={} permanent={} attemptNumber={} willRetry={}",
                outboxId, errorCode, permanent, attemptNumber, willRetry));
    }

    public static void emailProcessingError(UUID outboxId, Throwable exception) {
        LOGGER.error(
                "action=email_outbox_processing_error outboxId={} errorCode=OUTBOX_PROCESSING_FAILED exceptionClass={}",
                outboxId, exception.getClass().getName(), SafeLog.sanitize(exception));
    }

    public static void systemConfigUpdateAfterCommit(
            UUID actorId, String key, String oldValue, String newValue) {
        String safeOldValue = SafeLog.configValue(key, oldValue);
        String safeNewValue = SafeLog.configValue(key, newValue);
        afterCommit(() -> LOGGER.info(
                "action=system_config_update actorId={} key={} oldValue={} newValue={}",
                actorId, key, safeOldValue, safeNewValue));
    }

    public static void passwordResetAfterCommit(
            UUID actorId, UUID targetId, String reason) {
        String safeReason = SafeLog.sanitize(reason);
        afterCommit(() -> LOGGER.info(
                "action=password_reset actorId={} targetId={} reason={}",
                actorId, targetId, safeReason));
    }

    private static void afterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }
}
