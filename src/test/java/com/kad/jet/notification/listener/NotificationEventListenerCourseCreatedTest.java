package com.kad.jet.notification.listener;

import com.kad.jet.course.model.Course;
import com.kad.jet.course.repository.CourseRepository;
import com.kad.jet.department.model.Department;
import com.kad.jet.notification.event.CourseCreatedEvent;
import com.kad.jet.notification.model.NotificationType;
import com.kad.jet.notification.service.NotificationService;
import com.kad.jet.registration.repository.RegistrationRepository;
import com.kad.jet.student.model.StudentProfile;
import com.kad.jet.student.repository.StudentProfileRepository;
import com.kad.jet.user.model.UserRole;
import com.kad.jet.user.model._User;
import com.kad.jet.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class NotificationEventListenerCourseCreatedTest {

    @Mock private NotificationService notificationService;
    @Mock private UserRepository userRepository;
    @Mock private RegistrationRepository registrationRepository;
    @Mock private CourseRepository courseRepository;
    @Mock private StudentProfileRepository studentProfileRepository;

    private NotificationEventListener listener;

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
    void unrestrictedCourseNotifiesAllActiveStudentsAndCourseAdministratorsOnce() {
        _User actor = user(UserRole.DEAN);
        _User studentOne = user(UserRole.STUDENT);
        _User studentTwo = user(UserRole.STUDENT);
        _User itAdmin = user(UserRole.IT_ADMIN);
        _User superAdmin = user(UserRole.SUPER_ADMIN);
        UUID courseId = UUID.randomUUID();
        Course course = course(courseId, false, UUID.randomUUID());
        configureEvent(actor, course);
        when(studentProfileRepository.findAllActiveStudentProfiles())
                .thenReturn(List.of(profile(studentOne), profile(studentTwo), profile(studentOne)));
        when(userRepository.findByUserRoleInAndIsActiveTrue(anyList()))
                .thenReturn(List.of(actor, itAdmin, superAdmin));

        listener.onCourseCreatedEventListener(
                new CourseCreatedEvent(actor.getId(), "BIO101", courseId));

        assertRecipients(
                actor, studentOne, studentTwo, itAdmin, superAdmin);
        verify(studentProfileRepository).findAllActiveStudentProfiles();
        verify(studentProfileRepository, never())
                .findActiveStudentProfilesByDepartmentId(any());
        verify(userRepository).findByUserRoleInAndIsActiveTrue(
                List.of(UserRole.DEAN, UserRole.IT_ADMIN, UserRole.SUPER_ADMIN));
    }

    @Test
    void restrictedCourseNotifiesDepartmentStudentsAndAllCourseAdministrators() {
        UUID departmentId = UUID.randomUUID();
        _User actor = user(UserRole.IT_ADMIN);
        _User departmentStudent = user(UserRole.STUDENT);
        _User dean = user(UserRole.DEAN);
        _User superAdmin = user(UserRole.SUPER_ADMIN);
        _User legacyHod = user(UserRole.HOD);
        UUID courseId = UUID.randomUUID();
        Course course = course(courseId, true, departmentId);
        course.getDepartment().setHod(legacyHod);
        configureEvent(actor, course);
        when(studentProfileRepository.findActiveStudentProfilesByDepartmentId(departmentId))
                .thenReturn(List.of(profile(departmentStudent)));
        when(userRepository.findByUserRoleInAndIsActiveTrue(anyList()))
                .thenReturn(List.of(actor, dean, superAdmin));

        listener.onCourseCreatedEventListener(
                new CourseCreatedEvent(actor.getId(), "BIO101", courseId));

        assertRecipients(actor, departmentStudent, dean, superAdmin);
        verify(studentProfileRepository).findActiveStudentProfilesByDepartmentId(departmentId);
        verify(studentProfileRepository, never()).findAllActiveStudentProfiles();
    }

    private void configureEvent(_User actor, Course course) {
        when(userRepository.findById(actor.getId())).thenReturn(Optional.of(actor));
        when(courseRepository.findById(course.getId())).thenReturn(Optional.of(course));
    }

    private void assertRecipients(_User... expected) {
        ArgumentCaptor<_User> recipients = ArgumentCaptor.forClass(_User.class);
        verify(notificationService, times(expected.length)).create(
                recipients.capture(),
                any(_User.class),
                eq(NotificationType.COURSE_CREATED),
                anyString(),
                anyString(),
                eq("COURSE"),
                any(UUID.class));
        Set<UUID> expectedIds = Arrays.stream(expected)
                .map(_User::getId)
                .collect(Collectors.toSet());
        Set<UUID> actualIds = recipients.getAllValues().stream()
                .map(_User::getId)
                .collect(Collectors.toSet());
        assertEquals(expected.length, recipients.getAllValues().size());
        assertEquals(expectedIds, actualIds);
    }

    private _User user(UserRole role) {
        return _User.builder()
                .id(UUID.randomUUID())
                .userRole(role)
                .isActive(true)
                .build();
    }

    private StudentProfile profile(_User user) {
        return StudentProfile.builder().id(user.getId()).user(user).build();
    }

    private Course course(UUID id, boolean restricted, UUID departmentId) {
        return Course.builder()
                .id(id)
                .courseCode("BIO101")
                .isDepartmentRestricted(restricted)
                .department(Department.builder().id(departmentId).name("Biology").build())
                .build();
    }
}
