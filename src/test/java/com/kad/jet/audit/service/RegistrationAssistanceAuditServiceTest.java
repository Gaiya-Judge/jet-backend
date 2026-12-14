package com.kad.jet.audit.service;

import com.kad.jet.audit.model.AuditLog;
import com.kad.jet.audit.repository.AuditLogRepository;
import com.kad.jet.registration.model.Registration;
import com.kad.jet.user.model._User;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class RegistrationAssistanceAuditServiceTest {

    @Mock private AuditLogRepository auditLogRepository;

    @Test
    void persistsActorActionRegistrationStudentReasonAndCourseIds() {
        RegistrationAssistanceAuditService service =
                new RegistrationAssistanceAuditService(auditLogRepository);
        UUID actorId = UUID.randomUUID();
        UUID studentId = UUID.randomUUID();
        UUID registrationId = UUID.randomUUID();
        UUID courseId = UUID.randomUUID();
        _User actor = _User.builder().id(actorId).build();
        Registration registration = Registration.builder()
                .id(registrationId)
                .student(_User.builder().id(studentId).build())
                .build();
        String reason = "Student requested a course update";

        service.recordAssistedAction(
                actor,
                registration,
                "REGISTRATION_COURSE_ADDED",
                reason,
                List.of(courseId));

        ArgumentCaptor<AuditLog> auditCaptor = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditLogRepository).save(auditCaptor.capture());
        AuditLog audit = auditCaptor.getValue();
        assertEquals(actorId, audit.getActor().getId());
        assertEquals("REGISTRATION_COURSE_ADDED", audit.getAction());
        assertEquals("registrations", audit.getTableName());
        assertEquals(registrationId, audit.getRecordId());

        Map<String, Object> state = audit.getAfterState();
        assertEquals(registrationId, state.get("registrationId"));
        assertEquals(studentId, state.get("studentId"));
        assertEquals(reason, state.get("assistReason"));
        assertEquals(List.of(courseId), state.get("courseIds"));
    }
}
