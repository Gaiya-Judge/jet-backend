package com.kad.jet.notification.listener;

import com.kad.jet.notification.event.PaymentVerifiedEvent;
import com.kad.jet.notification.event.ReconciliationJobPaymentVerifiedEvent;
import com.kad.jet.notification.model.NotificationType;
import com.kad.jet.notification.service.NotificationService;
import com.kad.jet.registration.repository.RegistrationRepository;
import com.kad.jet.course.repository.CourseRepository;
import com.kad.jet.student.repository.StudentProfileRepository;
import com.kad.jet.user.model._User;
import com.kad.jet.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.same;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doThrow;

@ExtendWith(MockitoExtension.class)
class NotificationEventListenerPaymentVerifiedTest {

    @Mock NotificationService notificationService;
    @Mock UserRepository userRepository;
    @Mock RegistrationRepository registrationRepository;
    @Mock CourseRepository courseRepository;
    @Mock StudentProfileRepository studentProfileRepository;

    private NotificationEventListener listener;
    private final UUID studentId = UUID.randomUUID();
    private final UUID paymentId = UUID.randomUUID();
    private final UUID tuitionAccountId = UUID.randomUUID();
    private final BigDecimal amount = new BigDecimal("70.00");
    private final _User student = new _User();

    @BeforeEach
    void setUp() {
        listener = new NotificationEventListener(
                notificationService,
                userRepository,
                registrationRepository,
                courseRepository,
                studentProfileRepository);
        when(userRepository.findById(studentId)).thenReturn(Optional.of(student));
    }

    @Test
    void unappliedVerifiedPaymentNotificationDoesNotClaimAccountCredit() {
        listener.onPaymentVerified(new PaymentVerifiedEvent(
                paymentId, tuitionAccountId, studentId, amount, false));

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notificationService).create(
                same(student),
                same(student),
                eq(NotificationType.PAYMENT_VERIFIED),
                eq("Payment Verified"),
                message.capture(),
                eq("TUITION_ACCOUNT"),
                eq(tuitionAccountId));

        assertTrue(message.getValue().contains("has been verified"));
        assertTrue(message.getValue().contains("was not applied"));
        assertFalse(message.getValue().contains("verified and applied"));
    }

    @Test
    void appliedVerifiedPaymentNotificationConfirmsAccountCredit() {
        listener.onPaymentVerified(new PaymentVerifiedEvent(
                paymentId, tuitionAccountId, studentId, amount, true));

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notificationService).create(
                same(student),
                same(student),
                eq(NotificationType.PAYMENT_VERIFIED),
                eq("Payment Verified"),
                message.capture(),
                eq("TUITION_ACCOUNT"),
                eq(tuitionAccountId));

        assertEquals(
                "Your payment of ₦70.00 has been verified and applied to your tuition account.",
                message.getValue());
    }

    @Test
    void unappliedReconciliationNotificationDoesNotClaimAccountCredit() {
        listener.onReconciliationJobPaymentVerifiedEventListener(
                new ReconciliationJobPaymentVerifiedEvent(
                        paymentId, tuitionAccountId, studentId, amount, false));

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notificationService).create(
                same(student),
                same(student),
                eq(NotificationType.PAYMENT_VERIFIED),
                eq("Payment Verified"),
                message.capture(),
                eq("TUITION_ACCOUNT"),
                eq(tuitionAccountId));

        assertTrue(message.getValue().contains("has been verified but was not applied"));
        assertFalse(message.getValue().contains("verified and applied"));
    }

    @Test
    void appliedReconciliationNotificationConfirmsAccountCredit() {
        listener.onReconciliationJobPaymentVerifiedEventListener(
                new ReconciliationJobPaymentVerifiedEvent(
                        paymentId, tuitionAccountId, studentId, amount, true));

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(notificationService).create(
                same(student),
                same(student),
                eq(NotificationType.PAYMENT_VERIFIED),
                eq("Payment Verified"),
                message.capture(),
                eq("TUITION_ACCOUNT"),
                eq(tuitionAccountId));

        assertEquals(
                "Your payment of ₦70.00 has been verified and applied to your tuition account.",
                message.getValue());
    }

    @Test
    void notificationPersistenceFailureDoesNotEscapePaymentListener() {
        when(notificationService.create(
                same(student),
                same(student),
                eq(NotificationType.PAYMENT_VERIFIED),
                anyString(),
                anyString(),
                eq("TUITION_ACCOUNT"),
                eq(tuitionAccountId)))
                .thenThrow(new IllegalStateException("notification persistence failed"));

        assertDoesNotThrow(() -> listener.onPaymentVerified(
                new PaymentVerifiedEvent(
                        paymentId, tuitionAccountId, studentId, amount, true)));
    }
}