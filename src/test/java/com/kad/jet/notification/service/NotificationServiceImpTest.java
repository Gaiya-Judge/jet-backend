package com.kad.jet.notification.service;

import com.kad.jet.config.SystemConfigKeys;
import com.kad.jet.config.service.SystemConfigService;
import com.kad.jet.notification.dto.NotificationResponse;
import com.kad.jet.notification.model.Notification;
import com.kad.jet.notification.model.NotificationType;
import com.kad.jet.notification.repository.NotificationRepository;
import com.kad.jet.user.model.UserRole;
import com.kad.jet.user.model._User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NotificationServiceImpTest {

    @Mock NotificationRepository notificationRepository;
    @Mock SystemConfigService systemConfigService;

    private NotificationServiceImp service;
    private _User recipient;
    private _User actor;

    @BeforeEach
    void setUp() {
        service = new NotificationServiceImp(
                notificationRepository,
                systemConfigService);
        recipient = user(UserRole.STUDENT);
        actor = user(UserRole.BURSAR);
    }

    @Test
    void createPersistsAnUnreadNotificationWhenEnabled() {
        UUID relatedEntityId = UUID.randomUUID();
        when(systemConfigService.getValue(SystemConfigKeys.NOTIFICATIONS_ENABLED))
                .thenReturn("true");
        when(notificationRepository.save(any(Notification.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        Notification created = service.create(
                recipient,
                actor,
                NotificationType.PAYMENT_VERIFIED,
                "Payment Verified",
                "Payment was applied.",
                "TUITION_ACCOUNT",
                relatedEntityId);

        assertSame(recipient, created.getRecipient());
        assertEquals(NotificationType.PAYMENT_VERIFIED, created.getType());
        assertEquals("Payment Verified", created.getTitle());
        assertEquals("Payment was applied.", created.getMessage());
        assertEquals("TUITION_ACCOUNT", created.getRelatedEntityType());
        assertEquals(relatedEntityId, created.getRelatedEntityId());
        assertFalse(created.getIsRead());
        assertNull(created.getReadAt());
        verify(notificationRepository).save(created);
    }

    @Test
    void createDoesNotPersistWhenNotificationsAreDisabled() {
        when(systemConfigService.getValue(SystemConfigKeys.NOTIFICATIONS_ENABLED))
                .thenReturn("false");

        Notification created = service.create(
                recipient,
                actor,
                NotificationType.PAYMENT_VERIFIED,
                "Payment Verified",
                "Payment was applied.",
                "TUITION_ACCOUNT",
                UUID.randomUUID());

        assertNull(created);
        verify(notificationRepository, never()).save(any(Notification.class));
    }

    @Test
    void createPropagatesMissingConfigurationAndDoesNotPersist() {
        ResponseStatusException missingConfig = new ResponseStatusException(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "system configuration missing");
        when(systemConfigService.getValue(SystemConfigKeys.NOTIFICATIONS_ENABLED))
                .thenThrow(missingConfig);

        ResponseStatusException thrown = assertThrows(
                ResponseStatusException.class,
                () -> service.create(
                        recipient,
                        actor,
                        NotificationType.PAYMENT_VERIFIED,
                        "Payment Verified",
                        "Payment was applied.",
                        "TUITION_ACCOUNT",
                        UUID.randomUUID()));

        assertSame(missingConfig, thrown);
        verify(notificationRepository, never()).save(any(Notification.class));
    }

    @Test
    void getMyNotificationsPreservesRecipientPaginationAndMapsResponseFields() {
        LocalDateTime createdAt = LocalDateTime.of(2026, 12, 3, 10, 15);
        Notification first = notification(
                recipient,
                NotificationType.PAYMENT_VERIFIED,
                "Payment Verified",
                createdAt);
        Notification second = notification(
                recipient,
                NotificationType.PAYMENT_FAILED,
                "Payment Failed",
                createdAt.minusMinutes(1));
        PageRequest pageable = PageRequest.of(1, 2);
        Page<Notification> repositoryPage =
                new PageImpl<>(List.of(first, second), pageable, 5);
        when(notificationRepository
                .findByRecipientIdOrderByCreatedAtDesc(recipient.getId(), pageable))
                .thenReturn(repositoryPage);

        Page<NotificationResponse> result =
                service.getMyNotifications(recipient, pageable);

        verify(notificationRepository)
                .findByRecipientIdOrderByCreatedAtDesc(recipient.getId(), pageable);
        assertEquals(5, result.getTotalElements());
        assertEquals(3, result.getTotalPages());
        assertEquals(1, result.getNumber());
        assertEquals(2, result.getSize());
        assertEquals(2, result.getNumberOfElements());

        NotificationResponse mapped = result.getContent().get(0);
        assertEquals(first.getId(), mapped.getId());
        assertEquals(NotificationType.PAYMENT_VERIFIED.name(), mapped.getType());
        assertEquals(first.getTitle(), mapped.getTitle());
        assertEquals(first.getMessage(), mapped.getMessage());
        assertEquals(first.getRelatedEntityType(), mapped.getRelatedEntityType());
        assertEquals(first.getRelatedEntityId(), mapped.getRelatedEntityId());
        assertEquals(first.getIsRead(), mapped.getIsRead());
        assertEquals(createdAt, mapped.getCreatedAt());
    }

    @Test
    void unreadCountIsQueriedForCurrentRecipientOnly() {
        when(notificationRepository.countByRecipientIdAndIsReadFalse(recipient.getId()))
                .thenReturn(4L);

        assertEquals(4L, service.getUnreadCount(recipient));

        verify(notificationRepository)
                .countByRecipientIdAndIsReadFalse(recipient.getId());
    }

    @Test
    void markAsReadUpdatesOwnedUnreadNotificationAndMapsResponse() {
        Notification notification = notification(
                recipient,
                NotificationType.PAYMENT_VERIFIED,
                "Payment Verified",
                LocalDateTime.of(2026, 12, 3, 10, 15));
        when(notificationRepository.findByIdAndRecipientId(
                notification.getId(), recipient.getId()))
                .thenReturn(Optional.of(notification));
        when(notificationRepository.save(notification)).thenReturn(notification);

        NotificationResponse result =
                service.markAsRead(recipient, notification.getId());

        assertTrue(notification.getIsRead());
        assertNotNull(notification.getReadAt());
        assertEquals(notification.getId(), result.getId());
        assertTrue(result.getIsRead());
        verify(notificationRepository)
                .findByIdAndRecipientId(notification.getId(), recipient.getId());
        verify(notificationRepository).save(notification);
    }

    @Test
    void markingAlreadyReadNotificationPreservesItsOriginalReadTimestamp() {
        LocalDateTime originalReadAt =
                LocalDateTime.of(2026, 12, 2, 9, 30);
        Notification notification = notification(
                recipient,
                NotificationType.PAYMENT_VERIFIED,
                "Payment Verified",
                LocalDateTime.of(2026, 12, 1, 9, 30));
        notification.setIsRead(true);
        notification.setReadAt(originalReadAt);
        when(notificationRepository.findByIdAndRecipientId(
                notification.getId(), recipient.getId()))
                .thenReturn(Optional.of(notification));
        when(notificationRepository.save(notification)).thenReturn(notification);

        service.markAsRead(recipient, notification.getId());

        assertEquals(originalReadAt, notification.getReadAt());
        verify(notificationRepository).save(notification);
    }

    @Test
    void userCannotMarkAnotherRecipientsNotificationAsRead() {
        UUID notificationId = UUID.randomUUID();
        when(notificationRepository.findByIdAndRecipientId(
                notificationId, recipient.getId()))
                .thenReturn(Optional.empty());

        ResponseStatusException thrown = assertThrows(
                ResponseStatusException.class,
                () -> service.markAsRead(recipient, notificationId));

        assertEquals(HttpStatus.NOT_FOUND, thrown.getStatusCode());
        verify(notificationRepository)
                .findByIdAndRecipientId(notificationId, recipient.getId());
        verify(notificationRepository, never()).save(any(Notification.class));
    }

    @Test
    void markAllAsReadUpdatesOnlyUnreadNotificationsReturnedForCurrentRecipient() {
        Notification unreadOne = notification(
                recipient,
                NotificationType.PAYMENT_VERIFIED,
                "First",
                LocalDateTime.of(2026, 12, 1, 9, 30));
        Notification unreadTwo = notification(
                recipient,
                NotificationType.PAYMENT_FAILED,
                "Second",
                LocalDateTime.of(2026, 12, 1, 9, 31));
        Notification alreadyRead = notification(
                recipient,
                NotificationType.PAYMENT_FAILED,
                "Already read",
                LocalDateTime.of(2026, 12, 1, 9, 32));
        alreadyRead.setIsRead(true);
        LocalDateTime originalReadAt =
                LocalDateTime.of(2026, 12, 2, 9, 30);
        alreadyRead.setReadAt(originalReadAt);
        Notification anotherRecipientsUnread = notification(
                actor,
                NotificationType.PAYMENT_FAILED,
                "Other recipient",
                LocalDateTime.of(2026, 12, 1, 9, 33));
        when(notificationRepository.findByRecipientIdAndIsReadFalse(recipient.getId()))
                .thenReturn(List.of(unreadOne, unreadTwo));

        service.markAllAsRead(recipient);

        verify(notificationRepository)
                .findByRecipientIdAndIsReadFalse(recipient.getId());
        assertTrue(unreadOne.getIsRead());
        assertNotNull(unreadOne.getReadAt());
        assertTrue(unreadTwo.getIsRead());
        assertNotNull(unreadTwo.getReadAt());
        assertTrue(alreadyRead.getIsRead());
        assertEquals(originalReadAt, alreadyRead.getReadAt());
        assertFalse(anotherRecipientsUnread.getIsRead());
        assertNull(anotherRecipientsUnread.getReadAt());
        verify(notificationRepository, never()).save(any(Notification.class));
    }

    private Notification notification(
            _User notificationRecipient,
            NotificationType type,
            String title,
            LocalDateTime createdAt) {
        return Notification.builder()
                .id(UUID.randomUUID())
                .recipient(notificationRecipient)
                .type(type)
                .title(title)
                .message("Notification message")
                .relatedEntityType("TUITION_ACCOUNT")
                .relatedEntityId(UUID.randomUUID())
                .isRead(false)
                .createdAt(createdAt)
                .build();
    }

    private _User user(UserRole role) {
        return _User.builder()
                .id(UUID.randomUUID())
                .userRole(role)
                .build();
    }
}
