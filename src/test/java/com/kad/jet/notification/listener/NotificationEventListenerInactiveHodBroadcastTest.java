package com.kad.jet.notification.listener;

import com.kad.jet.course.repository.CourseRepository;
import com.kad.jet.notification.event.FeeStructureCreatedEvent;
import com.kad.jet.notification.event.FeeStructureUpdatedEvent;
import com.kad.jet.notification.event.SemesterUpdatedStatusEvent;
import com.kad.jet.notification.model.NotificationType;
import com.kad.jet.notification.service.NotificationService;
import com.kad.jet.registration.repository.RegistrationRepository;
import com.kad.jet.semester.model.SemesterStatus;
import com.kad.jet.semester.model.SemesterType;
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

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class NotificationEventListenerInactiveHodBroadcastTest {

    @Mock private NotificationService notificationService;
    @Mock private UserRepository userRepository;
    @Mock private RegistrationRepository registrationRepository;
    @Mock private CourseRepository courseRepository;
    @Mock private StudentProfileRepository studentProfileRepository;

    private NotificationEventListener listener;
    private final _User hod = user(UserRole.HOD);
    private final _User student = user(UserRole.STUDENT);
    private final _User dean = user(UserRole.DEAN);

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
    void semesterStatusBroadcastExcludesHodAndKeepsOtherActiveRecipients() {
        assertBroadcastRecipients(
                UserRole.IT_ADMIN,
                NotificationType.NEW_SEMESTER_UPDATE,
                actorId -> listener.onSemesterUpdatedStatusEventListener(
                        new SemesterUpdatedStatusEvent(
                                UUID.randomUUID(), SemesterStatus.ACTIVE, actorId)));
    }

    @Test
    void feeStructureCreatedBroadcastExcludesHodAndKeepsOtherActiveRecipients() {
        assertBroadcastRecipients(
                UserRole.BURSAR,
                NotificationType.FEE_STRUCTURE_SET,
                actorId -> listener.onFeeStructureCreatedEventListener(
                        new FeeStructureCreatedEvent(
                                UUID.randomUUID(),
                                UUID.randomUUID(),
                                SemesterType.FIRST,
                                actorId)));
    }

    @Test
    void feeStructureUpdatedBroadcastExcludesHodAndKeepsOtherActiveRecipients() {
        assertBroadcastRecipients(
                UserRole.BURSAR,
                NotificationType.FEE_STRUCTURE_UPDATED,
                actorId -> listener.onFeeStructureUpdatedEventListener(
                        new FeeStructureUpdatedEvent(
                                UUID.randomUUID(), actorId, UUID.randomUUID())));
    }

    private void assertBroadcastRecipients(
            UserRole actorRole,
            NotificationType notificationType,
            Consumer<UUID> publishEvent) {
        _User actor = user(actorRole);
        when(userRepository.findById(actor.getId())).thenReturn(Optional.of(actor));
        when(userRepository.findByIsActiveTrue())
                .thenReturn(List.of(actor, hod, student, dean));

        publishEvent.accept(actor.getId());

        ArgumentCaptor<_User> recipients = ArgumentCaptor.forClass(_User.class);
        verify(notificationService, times(2)).create(
                recipients.capture(),
                any(_User.class),
                eq(notificationType),
                anyString(),
                anyString(),
                anyString(),
                any(UUID.class));
        Set<UUID> actualIds = recipients.getAllValues().stream()
                .map(_User::getId)
                .collect(Collectors.toSet());
        assertEquals(Set.of(student.getId(), dean.getId()), actualIds);
    }

    private static _User user(UserRole role) {
        return _User.builder()
                .id(UUID.randomUUID())
                .userRole(role)
                .isActive(true)
                .isBanned(false)
                .build();
    }
}
