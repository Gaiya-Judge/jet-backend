package com.kad.jet.notification.service;

import com.kad.jet.config.SystemConfigKeys;
import com.kad.jet.config.model.SystemConfig;
import com.kad.jet.config.repository.SystemConfigRepository;
import com.kad.jet.notification.event.PaymentVerifiedEvent;
import com.kad.jet.notification.model.Notification;
import com.kad.jet.notification.model.NotificationType;
import com.kad.jet.notification.repository.NotificationRepository;
import com.kad.jet.user.model.UserRole;
import com.kad.jet.user.model._User;
import com.kad.jet.user.repository.UserRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
class NotificationAfterCommitIntegrationTest {

    @Autowired private ApplicationEventPublisher eventPublisher;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private SystemConfigRepository systemConfigRepository;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private JdbcTemplate jdbcTemplate;

    @PersistenceContext
    private EntityManager entityManager;

    private UUID studentId;
    private String previousNotificationsEnabled;
    private boolean notificationsConfigExisted;

    @BeforeEach
    void createFixture() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            _User student = userRepository.save(_User.builder()
                    .fullName("Notification integration student")
                    .email("notification-" + UUID.randomUUID() + "@example.test")
                    .password("test-password")
                    .userRole(UserRole.STUDENT)
                    .isActive(true)
                    .isBanned(false)
                    .build());
            studentId = student.getId();

            SystemConfig config = systemConfigRepository
                    .findById(SystemConfigKeys.NOTIFICATIONS_ENABLED)
                    .orElse(null);
            notificationsConfigExisted = config != null;
            previousNotificationsEnabled = config == null
                    ? null
                    : config.getConfigValue();
            if (config == null) {
                config = SystemConfig.builder()
                        .configKey(SystemConfigKeys.NOTIFICATIONS_ENABLED)
                        .description("Notification integration test setting")
                        .build();
            }
            config.setConfigValue("true");
            systemConfigRepository.save(config);
        });
    }

    @AfterEach
    void cleanUpFixture() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbcTemplate.update(
                    "delete from notifications where recipient_id = ?",
                    studentId);
            userRepository.deleteById(studentId);

            if (notificationsConfigExisted) {
                SystemConfig config = systemConfigRepository
                        .findById(SystemConfigKeys.NOTIFICATIONS_ENABLED)
                        .orElseGet(() -> SystemConfig.builder()
                                .configKey(SystemConfigKeys.NOTIFICATIONS_ENABLED)
                                .description("Notification integration test setting")
                                .build());
                config.setConfigValue(previousNotificationsEnabled);
                systemConfigRepository.save(config);
            } else {
                systemConfigRepository
                        .findById(SystemConfigKeys.NOTIFICATIONS_ENABLED)
                        .ifPresent(systemConfigRepository::delete);
            }
            entityManager.flush();
        });
    }

    @Test
    void paymentNotificationPersistsInAnIndependentTransactionAfterCommit() {
        String result = new TransactionTemplate(transactionManager)
                .execute(status -> {
                    _User student = userRepository.findById(studentId)
                            .orElseThrow();
                    student.setFullName("Committed student update");
                    userRepository.save(student);
                    eventPublisher.publishEvent(new PaymentVerifiedEvent(
                            UUID.randomUUID(),
                            UUID.randomUUID(),
                            studentId,
                            new BigDecimal("25.00"),
                            true));
                    assertEquals(0,
                            notificationRepository.countByRecipientIdAndIsReadFalse(
                                    studentId));
                    return "payment operation completed";
                });

        assertEquals("payment operation completed", result);
        assertEquals("Committed student update",
                userRepository.findById(studentId).orElseThrow().getFullName());

        var notifications = notificationRepository
                .findByRecipientIdOrderByCreatedAtDesc(
                        studentId,
                        org.springframework.data.domain.PageRequest.of(0, 10))
                .getContent();
        assertEquals(1, notifications.size());
        Notification notification = notifications.get(0);
        assertEquals(NotificationType.PAYMENT_VERIFIED, notification.getType());
        assertTrue(notification.getMessage().contains(
                "verified and applied to your tuition account"));
        assertNotNull(notification.getId());
    }

    @Test
    void notificationConfigurationFailureDoesNotFailCommittedOperation() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                systemConfigRepository.deleteById(
                        SystemConfigKeys.NOTIFICATIONS_ENABLED));

        String result = new TransactionTemplate(transactionManager)
                .execute(status -> {
                    _User student = userRepository.findById(studentId)
                            .orElseThrow();
                    student.setFullName("Operation committed despite notification failure");
                    userRepository.save(student);
                    eventPublisher.publishEvent(new PaymentVerifiedEvent(
                            UUID.randomUUID(),
                            UUID.randomUUID(),
                            studentId,
                            new BigDecimal("25.00"),
                            true));
                    return "payment operation completed";
                });

        assertEquals("payment operation completed", result);
        assertEquals(
                "Operation committed despite notification failure",
                userRepository.findById(studentId).orElseThrow().getFullName());
        assertTrue(notificationRepository
                .findByRecipientIdOrderByCreatedAtDesc(
                        studentId,
                        org.springframework.data.domain.PageRequest.of(0, 10))
                .isEmpty());
    }
}
