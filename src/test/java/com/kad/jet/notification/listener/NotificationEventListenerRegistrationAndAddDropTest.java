package com.kad.jet.notification.listener;

import com.kad.jet.course.repository.CourseRepository;
import com.kad.jet.notification.event.AddDropCourseEvent;
import com.kad.jet.notification.event.RegistrationSubmittedEvent;
import com.kad.jet.notification.model.NotificationType;
import com.kad.jet.notification.service.NotificationService;
import com.kad.jet.registration.model.Registration;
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
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NotificationEventListenerRegistrationAndAddDropTest {

    @Mock NotificationService notificationService;
    @Mock UserRepository userRepository;
    @Mock RegistrationRepository registrationRepository;
    @Mock CourseRepository courseRepository;
    @Mock StudentProfileRepository studentProfileRepository;

    private NotificationEventListener listener;
    private final UUID registrationId = UUID.randomUUID();
    private final UUID studentId = UUID.randomUUID();
    private final UUID actorId = UUID.randomUUID();
    private final _User student = _User.builder()
            .id(studentId)
            .fullName("Student Name")
            .userRole(UserRole.STUDENT)
            .build();
    private final _User actor = _User.builder()
            .id(actorId)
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
    void registrationSubmissionNotifiesStudentAndEachActiveDean() {
        givenRegistrationSubmissionLookupsSucceed();
        _User firstDean = dean("First Dean");
        _User secondDean = dean("Second Dean");
        when(userRepository.findByUserRoleAndIsActiveTrue(UserRole.DEAN))
                .thenReturn(List.of(firstDean, secondDean));

        listener.onRegistrationSubmittedEventListener(registrationSubmittedEvent());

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
                same(student),
                eq(NotificationType.REGISTRATION_SUBMITTED),
                eq("Registration Submitted"),
                eq("Your registration has been submitted. " +
                        "Please wait for approval from the dean."),
                eq("REGISTRATION"),
                eq(registrationId));
        verify(notificationService).create(
                same(firstDean),
                same(student),
                eq(NotificationType.REGISTRATION_SUBMITTED),
                eq("Registration Submitted"),
                eq("Registration for Student Name has been submitted." +
                        " With Id: " + registrationId +
                        ". Please review and approve."),
                eq("REGISTRATION"),
                eq(registrationId));
        verify(notificationService).create(
                same(secondDean),
                same(student),
                eq(NotificationType.REGISTRATION_SUBMITTED),
                eq("Registration Submitted"),
                eq("Registration for Student Name has been submitted." +
                        " With Id: " + registrationId +
                        ". Please review and approve."),
                eq("REGISTRATION"),
                eq(registrationId));
    }

    @Test
    void registrationSubmissionStillNotifiesStudentWhenNoActiveDeansExist() {
        givenRegistrationSubmissionLookupsSucceed();
        when(userRepository.findByUserRoleAndIsActiveTrue(UserRole.DEAN))
                .thenReturn(List.of());

        listener.onRegistrationSubmittedEventListener(registrationSubmittedEvent());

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
                same(student),
                eq(NotificationType.REGISTRATION_SUBMITTED),
                eq("Registration Submitted"),
                eq("Your registration has been submitted. " +
                        "Please wait for approval from the dean."),
                eq("REGISTRATION"),
                eq(registrationId));
    }

    @Test
    void missingRegistrationStudentIsCaughtBeforeRegistrationLookup() {
        when(userRepository.findById(studentId)).thenReturn(Optional.empty());

        assertDoesNotThrow(() ->
                listener.onRegistrationSubmittedEventListener(registrationSubmittedEvent()));

        verify(registrationRepository, never()).findById(registrationId);
        verify(notificationService, never()).create(
                any(_User.class),
                any(_User.class),
                any(NotificationType.class),
                anyString(),
                anyString(),
                anyString(),
                any(UUID.class));
        verify(userRepository, never())
                .findByUserRoleAndIsActiveTrue(UserRole.DEAN);
    }

    @Test
    void missingRegistrationIsCaughtWithoutCreatingNotifications() {
        when(userRepository.findById(studentId)).thenReturn(Optional.of(student));
        when(registrationRepository.findById(registrationId)).thenReturn(Optional.empty());

        assertDoesNotThrow(() ->
                listener.onRegistrationSubmittedEventListener(registrationSubmittedEvent()));

        verify(notificationService, never()).create(
                any(_User.class),
                any(_User.class),
                any(NotificationType.class),
                anyString(),
                anyString(),
                anyString(),
                any(UUID.class));
        verify(userRepository, never())
                .findByUserRoleAndIsActiveTrue(UserRole.DEAN);
    }

    @Test
    void addedCourseNotifiesStudentWithCourseCodeAndRegistrationReference() {
        givenAddDropUsersExist();

        listener.onAddDropCourse(addDropEvent(true));

        verify(notificationService).create(
                same(student),
                same(actor),
                eq(NotificationType.ADD_DROP_COURSE_ADDED),
                eq("Course Added"),
                eq("Course BIO 101 was added to your registration during the add/drop window."),
                eq("REGISTRATION"),
                eq(registrationId));
    }

    @Test
    void droppedCourseNotifiesStudentWithCourseCodeAndRegistrationReference() {
        givenAddDropUsersExist();

        listener.onAddDropCourse(addDropEvent(false));

        verify(notificationService).create(
                same(student),
                same(actor),
                eq(NotificationType.ADD_DROP_COURSE_DROPPED),
                eq("Course Dropped"),
                eq("Course BIO 101 was dropped from your registration during the add/drop window."),
                eq("REGISTRATION"),
                eq(registrationId));
    }

    @Test
    void missingAddDropActorIsCaughtWithoutCreatingNotification() {
        when(userRepository.findById(studentId)).thenReturn(Optional.of(student));
        when(userRepository.findById(actorId)).thenReturn(Optional.empty());

        assertDoesNotThrow(() -> listener.onAddDropCourse(addDropEvent(true)));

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
    void missingAddDropStudentIsCaughtBeforeActorLookup() {
        when(userRepository.findById(studentId)).thenReturn(Optional.empty());

        assertDoesNotThrow(() -> listener.onAddDropCourse(addDropEvent(true)));

        verify(userRepository, never()).findById(actorId);
        verify(notificationService, never()).create(
                any(_User.class),
                any(_User.class),
                any(NotificationType.class),
                anyString(),
                anyString(),
                anyString(),
                any(UUID.class));
    }

    private void givenRegistrationSubmissionLookupsSucceed() {
        when(userRepository.findById(studentId)).thenReturn(Optional.of(student));
        when(registrationRepository.findById(registrationId))
                .thenReturn(Optional.of(Registration.builder().id(registrationId).build()));
    }

    private void givenAddDropUsersExist() {
        when(userRepository.findById(studentId)).thenReturn(Optional.of(student));
        when(userRepository.findById(actorId)).thenReturn(Optional.of(actor));
    }

    private RegistrationSubmittedEvent registrationSubmittedEvent() {
        return new RegistrationSubmittedEvent(registrationId, studentId);
    }

    private AddDropCourseEvent addDropEvent(boolean added) {
        return new AddDropCourseEvent(
                registrationId, studentId, "BIO 101", actorId, added);
    }

    private static _User dean(String fullName) {
        return _User.builder()
                .id(UUID.randomUUID())
                .fullName(fullName)
                .userRole(UserRole.DEAN)
                .isActive(true)
                .build();
    }
}
