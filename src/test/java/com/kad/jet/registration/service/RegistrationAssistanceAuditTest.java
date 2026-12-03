package com.kad.jet.registration.service;

import com.kad.jet.audit.service.RegistrationAssistanceAuditService;
import com.kad.jet.config.SystemConfigKeys;
import com.kad.jet.config.service.SystemConfigService;
import com.kad.jet.course.model.Course;
import com.kad.jet.course.model.CourseType;
import com.kad.jet.course.repository.CourseRepository;
import com.kad.jet.finance.repository.AdminChargeRepository;
import com.kad.jet.finance.repository.CreditBalanceRepository;
import com.kad.jet.finance.repository.FeeStructureRepository;
import com.kad.jet.finance.repository.TuitionAccountRepository;
import com.kad.jet.finance.repository.WaiverRepository;
import com.kad.jet.notification.event.RegistrationSubmittedEvent;
import com.kad.jet.registration.dto.AddCourseRequest;
import com.kad.jet.registration.dto.AddDropCourseRequest;
import com.kad.jet.registration.dto.BulkAddCourseRequest;
import com.kad.jet.registration.dto.CreateRegistrationRequest;
import com.kad.jet.registration.dto.SubmitRegistrationRequest;
import com.kad.jet.registration.model.Registration;
import com.kad.jet.registration.model.RegistrationStatus;
import com.kad.jet.registration.repository.RegistrationItemRepository;
import com.kad.jet.registration.repository.RegistrationRepository;
import com.kad.jet.semester.model.Semester;
import com.kad.jet.semester.model.SemesterStatus;
import com.kad.jet.semester.model.SemesterType;
import com.kad.jet.semester.repository.SemesterRepository;
import com.kad.jet.student.model.StudentProfile;
import com.kad.jet.student.repository.StudentGradeRepository;
import com.kad.jet.student.repository.StudentProfileRepository;
import com.kad.jet.user.model.UserRole;
import com.kad.jet.user.model._User;
import com.kad.jet.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RegistrationAssistanceAuditTest {

    @Mock private RegistrationRepository registrationRepository;
    @Mock private RegistrationItemRepository registrationItemRepository;
    @Mock private CourseRepository courseRepository;
    @Mock private SemesterRepository semesterRepository;
    @Mock private StudentGradeRepository studentGradeRepository;
    @Mock private StudentProfileRepository studentProfileRepository;
    @Mock private TuitionAccountRepository tuitionRepository;
    @Mock private FeeStructureRepository feeStructureRepository;
    @Mock private AdminChargeRepository adminChargeRepository;
    @Mock private WaiverRepository waiverRepository;
    @Mock private CreditBalanceRepository creditBalanceRepository;
    @Mock private UserRepository userRepository;
    @Mock private SystemConfigService systemConfigService;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private RegistrationAssistanceAuditService assistanceAuditService;

    @InjectMocks private RegistrationServiceImp service;

    private _User admin;
    private _User superAdmin;
    private _User student;

    @BeforeEach
    void setUp() {
        admin = user(UserRole.IT_ADMIN);
        superAdmin = user(UserRole.SUPER_ADMIN);
        student = user(UserRole.STUDENT);
    }

    @Test
    void everyAssistedRegistrationOperationRequiresANonblankReason() {
        UUID registrationId = UUID.randomUUID();
        UUID courseId = UUID.randomUUID();

        for (_User actor : List.of(admin, superAdmin)) {
            for (String reason : new String[]{null, "", " \t "}) {
                assertReasonRequired(() -> service.createDraft(
                        actor, createRequest(reason)));

                AddCourseRequest addCourse = new AddCourseRequest();
                addCourse.setCourseId(courseId);
                addCourse.setAssistReason(reason);
                assertReasonRequired(() -> service.addCourse(actor, registrationId, addCourse));

                BulkAddCourseRequest bulkAdd = new BulkAddCourseRequest();
                bulkAdd.setCourseIds(List.of(courseId));
                bulkAdd.setAssistReason(reason);
                assertReasonRequired(() -> service.addCourses(actor, registrationId, bulkAdd));

                assertReasonRequired(() -> service.removeCourse(
                        actor, registrationId, courseId, reason));

                assertReasonRequired(() -> service.submitRegistration(
                        actor, registrationId, submitRequest(reason)));

                AddDropCourseRequest addDrop = new AddDropCourseRequest();
                addDrop.setCourseId(courseId);
                addDrop.setAssistReason(reason);
                assertReasonRequired(() -> service.addCourseDuringAddDrop(
                        actor, registrationId, addDrop));

                assertReasonRequired(() -> service.dropCourseDuringAddDrop(
                        actor, registrationId, courseId, reason));
            }
        }

        verifyNoInteractions(
                registrationRepository,
                registrationItemRepository,
                courseRepository,
                semesterRepository,
                studentGradeRepository,
                studentProfileRepository,
                tuitionRepository,
                feeStructureRepository,
                adminChargeRepository,
                waiverRepository,
                creditBalanceRepository,
                userRepository,
                systemConfigService,
                eventPublisher,
                assistanceAuditService);
    }

    @Test
    void assistedDraftCreationPersistsAuditWithActorStudentRegistrationAndReason() {
        String reason = "Requested by the student";
        UUID registrationId = UUID.randomUUID();
        Semester semester = Semester.builder()
                .id(UUID.randomUUID())
                .semesterType(SemesterType.FIRST)
                .status(SemesterStatus.ACTIVE)
                .build();
        StudentProfile profile = StudentProfile.builder()
                .id(student.getId())
                .matricNumber("JET/001")
                .build();
        AtomicReference<Registration> saved = new AtomicReference<>();

        when(userRepository.findById(student.getId())).thenReturn(Optional.of(student));
        when(semesterRepository.findByStatus(SemesterStatus.ACTIVE))
                .thenReturn(Optional.of(semester));
        when(registrationRepository.existsByStudentIdAndSemesterId(
                student.getId(), semester.getId())).thenReturn(false);
        when(tuitionRepository.findByStudentId(student.getId())).thenReturn(List.of());
        when(registrationItemRepository.findByRegistrationId(registrationId))
                .thenReturn(List.of());
        when(studentGradeRepository.findByStudentId(student.getId())).thenReturn(List.of());
        when(studentProfileRepository.findById(student.getId()))
                .thenReturn(Optional.of(profile));
        when(tuitionRepository.findByRegistrationIdIn(anyList())).thenReturn(List.of());
        when(registrationRepository.save(any(Registration.class))).thenAnswer(invocation -> {
            Registration registration = invocation.getArgument(0);
            registration.setId(registrationId);
            saved.set(registration);
            return registration;
        });
        when(registrationRepository.findById(registrationId))
                .thenAnswer(invocation -> Optional.of(saved.get()));

        CreateRegistrationRequest request = new CreateRegistrationRequest();
        request.setStudentId(student.getId());
        request.setAssistReason(reason);

        service.createDraft(admin, request);

        ArgumentCaptor<Registration> registrationCaptor =
                ArgumentCaptor.forClass(Registration.class);
        verify(assistanceAuditService).recordAssistedAction(
                eq(admin),
                registrationCaptor.capture(),
                eq("REGISTRATION_DRAFT_CREATED"),
                eq(reason),
                eq(List.of()));
        assertEquals(registrationId, registrationCaptor.getValue().getId());
        assertEquals(student.getId(), registrationCaptor.getValue().getStudent().getId());
        assertEquals(admin, registrationCaptor.getValue().getAssistedBy());
        assertEquals(reason, registrationCaptor.getValue().getAssistReason());
    }

    @Test
    void assistedBulkAddAuditsOnlySuccessfulCourseIdsAndKeepsPartialFailures() {
        UUID registrationId = UUID.randomUUID();
        UUID addedCourseId = UUID.randomUUID();
        UUID missingCourseId = UUID.randomUUID();
        String reason = "Approved course selections";
        Semester semester = Semester.builder()
                .id(UUID.randomUUID())
                .semesterType(SemesterType.FIRST)
                .build();
        Registration registration = Registration.builder()
                .id(registrationId)
                .student(student)
                .semester(semester)
                .status(RegistrationStatus.DRAFT)
                .totalCreditUnits(0)
                .build();
        StudentProfile profile = StudentProfile.builder()
                .id(student.getId())
                .matricNumber("JET/001")
                .level(100)
                .build();
        Course course = Course.builder()
                .id(addedCourseId)
                .courseCode("JET101")
                .title("Introductory Course")
                .level(100)
                .creditUnits(3)
                .courseType(CourseType.COMPULSORY)
                .semesterType(SemesterType.FIRST)
                .isDepartmentRestricted(false)
                .build();

        when(registrationRepository.findById(registrationId))
                .thenReturn(Optional.of(registration));
        when(registrationRepository.save(any(Registration.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(registrationItemRepository.findByRegistrationId(registrationId))
                .thenReturn(List.of());
        when(studentGradeRepository.findByStudentId(student.getId())).thenReturn(List.of());
        when(studentProfileRepository.findById(student.getId()))
                .thenReturn(Optional.of(profile));
        when(courseRepository.findById(addedCourseId)).thenReturn(Optional.of(course));
        when(courseRepository.findById(missingCourseId)).thenReturn(Optional.empty());
        when(registrationItemRepository.existsByRegistrationIdAndCourseId(
                registrationId, addedCourseId)).thenReturn(false);
        when(systemConfigService.getIntValue(SystemConfigKeys.MAX_CREDIT_UNITS))
                .thenReturn(30);
        when(tuitionRepository.findByRegistrationIdIn(anyList())).thenReturn(List.of());

        BulkAddCourseRequest request = new BulkAddCourseRequest();
        request.setCourseIds(List.of(addedCourseId, missingCourseId));
        request.setAssistReason(reason);

        var response = service.addCourses(admin, registrationId, request);

        assertEquals(List.of(addedCourseId), response.getAdded());
        assertEquals(1, response.getFailed().size());
        assertEquals(missingCourseId, response.getFailed().get(0).getCourseId());
        verify(assistanceAuditService).recordAssistedAction(
                admin,
                registration,
                "REGISTRATION_COURSES_BULK_ADDED",
                reason,
                List.of(addedCourseId));
    }

    @Test
    void failedAssistedOperationDoesNotWriteAudit() {
        UUID registrationId = UUID.randomUUID();
        UUID missingCourseId = UUID.randomUUID();
        Registration registration = Registration.builder()
                .id(registrationId)
                .student(student)
                .status(RegistrationStatus.DRAFT)
                .build();
        when(registrationRepository.findById(registrationId))
                .thenReturn(Optional.of(registration));
        when(courseRepository.findById(missingCourseId)).thenReturn(Optional.empty());

        AddCourseRequest request = new AddCourseRequest();
        request.setCourseId(missingCourseId);
        request.setAssistReason("Requested by the student");

        assertEquals(HttpStatus.NOT_FOUND, assertThrows(
                ResponseStatusException.class,
                () -> service.addCourse(admin, registrationId, request)).getStatusCode());

        verifyNoInteractions(assistanceAuditService);
    }

    private void assertReasonRequired(Runnable operation) {
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(
                ResponseStatusException.class, operation::run).getStatusCode());
    }

    private CreateRegistrationRequest createRequest(String reason) {
        CreateRegistrationRequest request = new CreateRegistrationRequest();
        request.setAssistReason(reason);
        return request;
    }

    private SubmitRegistrationRequest submitRequest(String reason) {
        SubmitRegistrationRequest request = new SubmitRegistrationRequest();
        request.setAssistReason(reason);
        return request;
    }

    private _User user(UserRole role) {
        return _User.builder()
                .id(UUID.randomUUID())
                .userRole(role)
                .build();
    }
}
