package com.kad.jet.audit.service;

import com.kad.jet.audit.model.AuditLog;
import com.kad.jet.audit.repository.AuditLogRepository;
import com.kad.jet.registration.model.Registration;
import com.kad.jet.registration.model.RegistrationStatus;
import com.kad.jet.registration.repository.RegistrationRepository;
import com.kad.jet.semester.model.Semester;
import com.kad.jet.semester.model.SemesterStatus;
import com.kad.jet.semester.model.SemesterType;
import com.kad.jet.semester.repository.SemesterRepository;
import com.kad.jet.user.model.UserRole;
import com.kad.jet.user.model._User;
import com.kad.jet.user.repository.UserRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
class RegistrationAssistanceAuditPostgresIntegrationTest {

    @Autowired private RegistrationAssistanceAuditService auditService;
    @Autowired private AuditLogRepository auditLogRepository;
    @Autowired private RegistrationRepository registrationRepository;
    @Autowired private SemesterRepository semesterRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private JdbcTemplate jdbcTemplate;

    @PersistenceContext
    private EntityManager entityManager;

    private Fixture fixture;

    @AfterEach
    void cleanUpFixture() {
        if (fixture == null) {
            return;
        }

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            entityManager.clear();
            auditLogRepository.deleteAll(
                    auditLogRepository.findByTableNameAndRecordId(
                            "registrations", fixture.registrationId()));
            registrationRepository.deleteById(fixture.registrationId());
            semesterRepository.deleteById(fixture.semesterId());
            userRepository.deleteById(fixture.actorId());
            userRepository.deleteById(fixture.studentId());
        });
    }

    @Test
    void persistsAssistedActionAndStructuredJsonbStateInPostgresql() {
        fixture = createFixture();
        UUID firstCourseId = UUID.randomUUID();
        UUID secondCourseId = UUID.randomUUID();
        String reason = "Requested by the student";
        String action = "REGISTRATION_COURSES_BULK_ADDED";

        UUID auditId = new TransactionTemplate(transactionManager).execute(status -> {
            _User actor = userRepository.findById(fixture.actorId()).orElseThrow();
            Registration registration = registrationRepository
                    .findById(fixture.registrationId()).orElseThrow();

            auditService.recordAssistedAction(
                    actor,
                    registration,
                    action,
                    reason,
                    List.of(firstCourseId, secondCourseId));
            entityManager.flush();

            List<AuditLog> records = auditLogRepository.findByTableNameAndRecordId(
                    "registrations", fixture.registrationId());
            assertEquals(1, records.size());
            return records.get(0).getId();
        });
        assertNotNull(auditId);

        PersistedAudit persisted = new TransactionTemplate(transactionManager)
                .execute(status -> {
                    entityManager.clear();
                    AuditLog audit = auditLogRepository.findById(auditId).orElseThrow();
                    Map<String, Object> afterState = audit.getAfterState();
                    return new PersistedAudit(
                            audit.getActor().getId(),
                            audit.getRecordId(),
                            audit.getAction(),
                            audit.getTableName(),
                            String.valueOf(afterState.get("registrationId")),
                            String.valueOf(afterState.get("studentId")),
                            String.valueOf(afterState.get("assistReason")),
                            ((List<?>) afterState.get("courseIds")).stream()
                                    .map(String::valueOf).toList(),
                            jdbcTemplate.queryForObject(
                                    "select jsonb_typeof(after_state) from audit_log where id = ?",
                                    String.class,
                                    auditId),
                            jdbcTemplate.queryForObject(
                                    "select after_state ->> 'assistReason' from audit_log where id = ?",
                                    String.class,
                                    auditId),
                            jdbcTemplate.queryForObject(
                                    "select after_state ->> 'studentId' from audit_log where id = ?",
                                    String.class,
                                    auditId),
                            jdbcTemplate.queryForObject(
                                    "select after_state -> 'courseIds' ->> 0 from audit_log where id = ?",
                                    String.class,
                                    auditId),
                            jdbcTemplate.execute((ConnectionCallback<String>) connection ->
                                    connection.getMetaData().getDatabaseProductName()));
                });

        assertNotNull(persisted);
        assertEquals("PostgreSQL", persisted.databaseProduct());
        assertEquals(fixture.actorId(), persisted.actorId());
        assertEquals(fixture.registrationId(), persisted.recordId());
        assertEquals(action, persisted.action());
        assertEquals("registrations", persisted.tableName());
        assertEquals(fixture.registrationId().toString(), persisted.registrationId());
        assertEquals(fixture.studentId().toString(), persisted.studentId());
        assertEquals(reason, persisted.assistReason());
        assertEquals(
                List.of(firstCourseId.toString(), secondCourseId.toString()),
                persisted.courseIds());
        assertEquals("object", persisted.jsonbType());
        assertEquals(reason, persisted.databaseReason());
        assertEquals(fixture.studentId().toString(), persisted.databaseStudentId());
        assertEquals(firstCourseId.toString(), persisted.databaseFirstCourseId());
    }

    @Test
    void registrationFailureRollsBackAuditAndRegistrationChangesTogether() {
        fixture = createFixture();
        String action = "REGISTRATION_SUBMITTED";

        assertThrows(DeliberateRollback.class, () ->
                new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                    _User actor = userRepository.findById(fixture.actorId()).orElseThrow();
                    Registration registration = registrationRepository
                            .findById(fixture.registrationId()).orElseThrow();
                    registration.setAssistReason("This change must roll back");
                    registrationRepository.save(registration);

                    auditService.recordAssistedAction(
                            actor,
                            registration,
                            action,
                            "Requested by the student",
                            List.of());
                    entityManager.flush();
                    throw new DeliberateRollback();
                }));

        RollbackState state = new TransactionTemplate(transactionManager).execute(status -> {
            entityManager.clear();
            Registration registration = registrationRepository
                    .findById(fixture.registrationId()).orElseThrow();
            return new RollbackState(
                    registration.getAssistReason(),
                    auditLogRepository.findByTableNameAndRecordId(
                            "registrations", fixture.registrationId()).size(),
                    jdbcTemplate.queryForObject(
                            "select count(*) from audit_log where table_name = 'registrations' and record_id = ?",
                            Long.class,
                            fixture.registrationId()));
        });

        assertNotNull(state);
        assertNull(state.registrationAssistReason());
        assertEquals(0, state.repositoryAuditCount());
        assertEquals(0L, state.databaseAuditCount());
    }

    @Test
    void auditServiceRequiresAnExistingTransaction() {
        fixture = createFixture();
        _User actor = _User.builder().id(fixture.actorId()).build();
        Registration registration = Registration.builder()
                .id(fixture.registrationId())
                .student(_User.builder().id(fixture.studentId()).build())
                .build();

        assertThrows(IllegalTransactionStateException.class, () ->
                auditService.recordAssistedAction(
                        actor,
                        registration,
                        "REGISTRATION_COURSE_ADDED",
                        "Requested by the student",
                        List.of(UUID.randomUUID())));
        assertTrue(auditLogRepository.findByTableNameAndRecordId(
                "registrations", fixture.registrationId()).isEmpty());
    }

    private Fixture createFixture() {
        String unique = UUID.randomUUID().toString();
        return new TransactionTemplate(transactionManager).execute(status -> {
            _User actor = userRepository.save(_User.builder()
                    .fullName("Task 30 Audit Actor")
                    .email("task30-actor-" + unique + "@example.test")
                    .password("integration-test-password")
                    .userRole(UserRole.IT_ADMIN)
                    .isActive(true)
                    .isBanned(false)
                    .build());
            _User student = userRepository.save(_User.builder()
                    .fullName("Task 30 Audit Student")
                    .email("task30-student-" + unique + "@example.test")
                    .password("integration-test-password")
                    .userRole(UserRole.STUDENT)
                    .isActive(true)
                    .isBanned(false)
                    .build());
            Semester semester = semesterRepository.save(Semester.builder()
                    .academicYear("Task30-" + unique)
                    .semesterType(SemesterType.FIRST)
                    .status(SemesterStatus.ACTIVE)
                    .build());
            Registration registration = registrationRepository.save(
                    Registration.builder()
                            .student(student)
                            .semester(semester)
                            .status(RegistrationStatus.DRAFT)
                            .totalCreditUnits(0)
                            .build());
            entityManager.flush();
            return new Fixture(
                    actor.getId(),
                    student.getId(),
                    semester.getId(),
                    registration.getId());
        });
    }

    private record Fixture(
            UUID actorId,
            UUID studentId,
            UUID semesterId,
            UUID registrationId) {
    }

    private record PersistedAudit(
            UUID actorId,
            UUID recordId,
            String action,
            String tableName,
            String registrationId,
            String studentId,
            String assistReason,
            List<String> courseIds,
            String jsonbType,
            String databaseReason,
            String databaseStudentId,
            String databaseFirstCourseId,
            String databaseProduct) {
    }

    private record RollbackState(
            String registrationAssistReason,
            int repositoryAuditCount,
            Long databaseAuditCount) {
    }

    private static class DeliberateRollback extends RuntimeException {
    }
}
