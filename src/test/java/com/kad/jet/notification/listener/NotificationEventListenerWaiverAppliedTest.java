package com.kad.jet.notification.listener;

import com.kad.jet.course.repository.CourseRepository;
import com.kad.jet.notification.event.WaiverAppliedEvent;
import com.kad.jet.notification.model.NotificationType;
import com.kad.jet.notification.service.NotificationService;
import com.kad.jet.registration.repository.RegistrationRepository;
import com.kad.jet.student.repository.StudentProfileRepository;
import com.kad.jet.user.model.UserRole;
import com.kad.jet.user.model._User;
import com.kad.jet.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NotificationEventListenerWaiverAppliedTest {

    @Mock NotificationService notificationService;
    @Mock UserRepository userRepository;
    @Mock RegistrationRepository registrationRepository;
    @Mock CourseRepository courseRepository;
    @Mock StudentProfileRepository studentProfileRepository;

    private NotificationEventListener listener;
    private final UUID waiverId = UUID.randomUUID();
    private final UUID tuitionAccountId = UUID.randomUUID();
    private final UUID studentId = UUID.randomUUID();
    private final UUID bursarId = UUID.randomUUID();
    private final _User student = _User.builder()
            .id(studentId)
            .fullName("Student Name")
            .userRole(UserRole.STUDENT)
            .build();
    private final _User bursar = _User.builder()
            .id(bursarId)
            .userRole(UserRole.BURSAR)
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
    void notifiesStudentWithBursarAsActorAndTuitionAccountReference() {
        givenRequiredUsersExist();
        when(userRepository.findByUserRoleAndIsActiveTrue(UserRole.SUPER_ADMIN))
                .thenReturn(List.of());

        listener.onWaiverApplied(event());

        verify(notificationService).create(
                same(student),
                same(bursar),
                eq(NotificationType.WAIVER_APPLIED),
                eq("Payment Waiver Applied"),
                eq("A waiver has been applied to your tuition account, " +
                        "reducing your minimum required payment."),
                eq("TUITION_ACCOUNT"),
                eq(tuitionAccountId));
    }

    @Test
    void notifiesEveryActiveSuperAdminWithBursarAsActorAndWaiverReference() {
        givenRequiredUsersExist();
        _User firstAdmin = admin("First Admin");
        _User secondAdmin = admin("Second Admin");
        when(userRepository.findByUserRoleAndIsActiveTrue(UserRole.SUPER_ADMIN))
                .thenReturn(List.of(firstAdmin, secondAdmin));

        listener.onWaiverApplied(event());

        verify(userRepository).findByUserRoleAndIsActiveTrue(UserRole.SUPER_ADMIN);
        verify(notificationService, times(3)).create(
                any(_User.class),
                any(_User.class),
                any(NotificationType.class),
                anyString(),
                anyString(),
                anyString(),
                any(UUID.class));
        verify(notificationService).create(
                same(student),
                same(bursar),
                eq(NotificationType.WAIVER_APPLIED),
                eq("Payment Waiver Applied"),
                eq("A waiver has been applied to your tuition account, " +
                        "reducing your minimum required payment."),
                eq("TUITION_ACCOUNT"),
                eq(tuitionAccountId));
        verify(notificationService).create(
                same(firstAdmin),
                same(bursar),
                eq(NotificationType.WAIVER_APPLIED),
                eq("Waiver Applied"),
                eq("A waiver has been applied to Student Name's tuition account " +
                        "(ID: " + tuitionAccountId + ")."),
                eq("WAIVER"),
                eq(waiverId));
        verify(notificationService).create(
                same(secondAdmin),
                same(bursar),
                eq(NotificationType.WAIVER_APPLIED),
                eq("Waiver Applied"),
                eq("A waiver has been applied to Student Name's tuition account " +
                        "(ID: " + tuitionAccountId + ")."),
                eq("WAIVER"),
                eq(waiverId));
    }

    @Test
    void createsStudentNotificationWhenThereAreNoActiveSuperAdmins() {
        givenRequiredUsersExist();
        when(userRepository.findByUserRoleAndIsActiveTrue(UserRole.SUPER_ADMIN))
                .thenReturn(List.of());

        listener.onWaiverApplied(event());

        verify(notificationService, times(1)).create(
                any(_User.class),
                any(_User.class),
                any(NotificationType.class),
                anyString(),
                anyString(),
                anyString(),
                any(UUID.class));
        verify(notificationService).create(
                same(student),
                same(bursar),
                eq(NotificationType.WAIVER_APPLIED),
                eq("Payment Waiver Applied"),
                eq("A waiver has been applied to your tuition account, " +
                        "reducing your minimum required payment."),
                eq("TUITION_ACCOUNT"),
                eq(tuitionAccountId));
    }

    @Test
    void missingStudentIsCaughtAndCreatesNoNotifications() {
        when(userRepository.findById(studentId)).thenReturn(Optional.empty());

        assertDoesNotThrow(() -> listener.onWaiverApplied(event()));

        verify(userRepository, never()).findById(bursarId);
        verify(notificationService, never()).create(
                any(_User.class),
                any(_User.class),
                any(NotificationType.class),
                anyString(),
                anyString(),
                anyString(),
                any(UUID.class));
        verify(userRepository, never())
                .findByUserRoleAndIsActiveTrue(UserRole.SUPER_ADMIN);
    }

    @Test
    void missingBursarIsCaughtAndCreatesNoNotifications() {
        when(userRepository.findById(studentId)).thenReturn(Optional.of(student));
        when(userRepository.findById(bursarId)).thenReturn(Optional.empty());

        assertDoesNotThrow(() -> listener.onWaiverApplied(event()));

        verify(notificationService, never()).create(
                any(_User.class),
                any(_User.class),
                any(NotificationType.class),
                anyString(),
                anyString(),
                anyString(),
                any(UUID.class));
        verify(userRepository, never())
                .findByUserRoleAndIsActiveTrue(UserRole.SUPER_ADMIN);
    }

    @Test
    void studentNotificationFailureIsCaughtAndStopsBeforeAdminNotifications() {
        givenRequiredUsersExist();
        doThrow(new IllegalStateException("notification persistence failed"))
                .when(notificationService).create(
                        same(student),
                        same(bursar),
                        eq(NotificationType.WAIVER_APPLIED),
                        anyString(),
                        anyString(),
                        eq("TUITION_ACCOUNT"),
                        eq(tuitionAccountId));

        assertDoesNotThrow(() -> listener.onWaiverApplied(event()));

        verify(notificationService, times(1)).create(
                any(_User.class),
                any(_User.class),
                any(NotificationType.class),
                anyString(),
                anyString(),
                anyString(),
                any(UUID.class));
        verify(userRepository, never())
                .findByUserRoleAndIsActiveTrue(UserRole.SUPER_ADMIN);
    }

    private void givenRequiredUsersExist() {
        when(userRepository.findById(studentId)).thenReturn(Optional.of(student));
        when(userRepository.findById(bursarId)).thenReturn(Optional.of(bursar));
    }

    private WaiverAppliedEvent event() {
        return new WaiverAppliedEvent(waiverId, tuitionAccountId, studentId, bursarId);
    }

    private static _User admin(String fullName) {
        return _User.builder()
                .id(UUID.randomUUID())
                .fullName(fullName)
                .userRole(UserRole.SUPER_ADMIN)
                .isActive(true)
                .build();
    }
}
