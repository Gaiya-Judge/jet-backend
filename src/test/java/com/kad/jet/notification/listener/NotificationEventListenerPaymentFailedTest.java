package com.kad.jet.notification.listener;

import com.kad.jet.course.repository.CourseRepository;
import com.kad.jet.notification.event.PaymentFailedEvent;
import com.kad.jet.notification.event.ReconciliationJobPaymentFailedEvent;
import com.kad.jet.notification.model.NotificationType;
import com.kad.jet.notification.service.NotificationService;
import com.kad.jet.registration.repository.RegistrationRepository;
import com.kad.jet.student.repository.StudentProfileRepository;
import com.kad.jet.user.model._User;
import com.kad.jet.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.same;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NotificationEventListenerPaymentFailedTest {

    @Mock NotificationService notificationService;
    @Mock UserRepository userRepository;
    @Mock RegistrationRepository registrationRepository;
    @Mock CourseRepository courseRepository;
    @Mock StudentProfileRepository studentProfileRepository;

    private NotificationEventListener listener;
    private final UUID studentId = UUID.randomUUID();
    private final UUID paymentId = UUID.randomUUID();
    private final _User student = _User.builder()
            .id(studentId)
            .build();

    @BeforeEach
    void setUp() {
        listener = new NotificationEventListener(
                notificationService,
                userRepository,
                registrationRepository,
                courseRepository,
                studentProfileRepository);
    }

    @Test
    void paymentFailureNotifiesStudentWithPaymentReference() {
        when(userRepository.findById(studentId))
                .thenReturn(Optional.of(student));

        listener.onPaymentFailed(
                new PaymentFailedEvent(paymentId, studentId, "verification declined"));

        verify(notificationService).create(
                same(student),
                same(student),
                eq(NotificationType.PAYMENT_FAILED),
                eq("Payment Failed"),
                eq("Your payment could not be verified. " +
                        "Please try again or contact the bursar."),
                eq("PAYMENT"),
                eq(paymentId));
    }

    @Test
    void reconciliationPaymentFailureNotifiesStudentWithPaymentReference() {
        when(userRepository.findById(studentId))
                .thenReturn(Optional.of(student));

        listener.onReconciliationJobPaymentFailedEventListener(
                new ReconciliationJobPaymentFailedEvent(paymentId, studentId));

        verify(notificationService).create(
                same(student),
                same(student),
                eq(NotificationType.PAYMENT_FAILED),
                eq("Payment Failed"),
                eq("Your payment could not be verified. " +
                        "Please try again or contact the bursar."),
                eq("PAYMENT"),
                eq(paymentId));
    }

    @Test
    void paymentFailureWithMissingStudentDoesNotCreateNotification() {
        when(userRepository.findById(studentId))
                .thenReturn(Optional.empty());

        assertDoesNotThrow(() -> listener.onPaymentFailed(
                new PaymentFailedEvent(paymentId, studentId, "verification declined")));

        verify(notificationService, never()).create(
                any(_User.class),
                any(_User.class),
                any(NotificationType.class),
                anyString(),
                anyString(),
                anyString(),
                any(UUID.class));
    }

    @Test
    void reconciliationFailureWithMissingStudentDoesNotCreateNotification() {
        when(userRepository.findById(studentId))
                .thenReturn(Optional.empty());

        assertDoesNotThrow(() ->
                listener.onReconciliationJobPaymentFailedEventListener(
                        new ReconciliationJobPaymentFailedEvent(paymentId, studentId)));

        verify(notificationService, never()).create(
                any(_User.class),
                any(_User.class),
                any(NotificationType.class),
                anyString(),
                anyString(),
                anyString(),
                any(UUID.class));
    }
}
