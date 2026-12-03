package com.kad.jet.registration.service;

import com.kad.jet.course.model.Course;
import com.kad.jet.course.model.CourseType;
import com.kad.jet.course.repository.CourseRepository;
import com.kad.jet.department.model.Department;
import com.kad.jet.department.repository.DepartmentRepository;
import com.kad.jet.finance.model.FeeStructure;
import com.kad.jet.finance.model.Payment;
import com.kad.jet.finance.model.PaymentMethod;
import com.kad.jet.finance.model.PaymentStatus;
import com.kad.jet.finance.model.TuitionAccount;
import com.kad.jet.finance.model.TuitionAccountStatus;
import com.kad.jet.finance.repository.FeeStructureRepository;
import com.kad.jet.finance.repository.PaymentRepository;
import com.kad.jet.finance.repository.TuitionAccountRepository;
import com.kad.jet.finance.service.TuitionAccountDomainService;
import com.kad.jet.program.model.Program;
import com.kad.jet.program.model.ProgramLevelType;
import com.kad.jet.program.repository.ProgramRepository;
import com.kad.jet.registration.dto.AddCourseRequest;
import com.kad.jet.registration.dto.CreateRegistrationRequest;
import com.kad.jet.registration.dto.DeanReviewRequest;
import com.kad.jet.registration.dto.RegistrationResponse;
import com.kad.jet.registration.dto.SubmitRegistrationRequest;
import com.kad.jet.registration.model.Registration;
import com.kad.jet.registration.model.RegistrationItem;
import com.kad.jet.registration.model.RegistrationStatus;
import com.kad.jet.registration.repository.RegistrationItemRepository;
import com.kad.jet.registration.repository.RegistrationRepository;
import com.kad.jet.registration.service.RegistrationService;
import com.kad.jet.semester.model.Semester;
import com.kad.jet.semester.model.SemesterStatus;
import com.kad.jet.semester.model.SemesterType;
import com.kad.jet.semester.repository.SemesterRepository;
import com.kad.jet.student.model.StudentProfile;
import com.kad.jet.student.repository.StudentProfileRepository;
import com.kad.jet.user.model.UserRole;
import com.kad.jet.user.model._User;
import com.kad.jet.user.repository.UserRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@Slf4j
class RegistrationLifecyclePostgresIntegrationTest {

    private static final BigDecimal NORMAL_COST_PER_CREDIT =
            new BigDecimal("12000.00");
    private static final BigDecimal MAX_FEE_STRUCTURE_COST =
            new BigDecimal("99999999.99");
    private static final String REJECTION_REMARKS =
            "Please correct the course selection and resubmit.";

    @Autowired private RegistrationService registrationService;
    @Autowired private TuitionAccountDomainService tuitionAccountDomainService;
    @Autowired private RegistrationRepository registrationRepository;
    @Autowired private RegistrationItemRepository registrationItemRepository;
    @Autowired private TuitionAccountRepository tuitionAccountRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private SemesterRepository semesterRepository;
    @Autowired private FeeStructureRepository feeStructureRepository;
    @Autowired private StudentProfileRepository studentProfileRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private CourseRepository courseRepository;
    @Autowired private DepartmentRepository departmentRepository;
    @Autowired private ProgramRepository programRepository;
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

            for (UUID registrationId : fixture.registrationIds) {
                jdbcTemplate.update(
                        "delete from notifications " +
                                "where related_entity_type = 'REGISTRATION' " +
                                "and related_entity_id = ?",
                        registrationId);

                Optional<TuitionAccount> account =
                        tuitionAccountRepository.findByRegistrationId(registrationId);
                account.ifPresent(value -> {
                    paymentRepository.deleteAll(
                            paymentRepository.findByTuitionAccountId(value.getId()));
                    tuitionAccountRepository.delete(value);
                });

                registrationItemRepository.deleteAll(
                        registrationItemRepository.findByRegistrationId(registrationId));
                registrationRepository.deleteById(registrationId);
            }

            feeStructureRepository.deleteById(fixture.feeStructureId);
            courseRepository.deleteById(fixture.courseId);
            studentProfileRepository.deleteById(fixture.studentId);
            departmentRepository.deleteById(fixture.departmentId);
            programRepository.deleteById(fixture.programId);

            semesterRepository.deleteById(fixture.semesterId);

            userRepository.deleteById(fixture.studentId);
            userRepository.deleteById(fixture.deanId);
            entityManager.flush();
        });
    }

    @Test
    void registrationApprovalPersistsOneCorrectlyCalculatedTuitionAccount() {
        fixture = createFixture(NORMAL_COST_PER_CREDIT);

        UUID registrationId = createAndSubmitRegistration(fixture);
        assertEquals(
                RegistrationStatus.PENDING_DEAN,
                persistedRegistration(registrationId).getStatus());

        RegistrationResponse approved = registrationService.approveRegistration(
                fixture.dean,
                registrationId,
                new DeanReviewRequest());
        assertEquals(RegistrationStatus.APPROVED, approved.getStatus());

        PersistedApproval persisted = new TransactionTemplate(transactionManager)
                .execute(status -> {
                    entityManager.clear();
                    Registration registration = registrationRepository
                            .findById(registrationId).orElseThrow();
                    List<TuitionAccount> accounts =
                            tuitionAccountRepository.findByRegistrationIdIn(
                                    List.of(registrationId));
                    assertEquals(1, accounts.size());
                    TuitionAccount account = accounts.get(0);
                    return new PersistedApproval(
                            registration.getId(),
                            registration.getStatus(),
                            account.getId(),
                            account.getTuitionAmount(),
                            account.getAdminChargesTotal(),
                            account.getWaiverAmount(),
                            account.getCreditCarriedForward(),
                            account.getTotalDue(),
                            account.getTotalPaid(),
                            account.getMinimumPayment(),
                            account.getBalance(),
                            account.getTuitionAccountStatus());
                });

        BigDecimal expectedTuition = NORMAL_COST_PER_CREDIT
                .multiply(BigDecimal.valueOf(fixture.creditUnits));
        BigDecimal expectedMinimumPayment = expectedTuition
                .multiply(BigDecimal.valueOf(fixture.minimumPaymentPercentage))
                .divide(BigDecimal.valueOf(100))
                .setScale(2, RoundingMode.CEILING);

        assertNotNull(persisted);
        assertEquals(registrationId, persisted.registrationId());
        assertEquals(RegistrationStatus.APPROVED, persisted.registrationStatus());
        assertNotNull(persisted.accountId());
        assertEquals(expectedTuition, persisted.tuitionAmount());
        assertEquals(new BigDecimal("0.00"), persisted.adminChargesTotal());
        assertEquals(new BigDecimal("0.00"), persisted.waiverAmount());
        assertEquals(new BigDecimal("0.00"), persisted.creditCarriedForward());
        assertEquals(expectedTuition, persisted.totalDue());
        assertEquals(new BigDecimal("0.00"), persisted.totalPaid());
        assertEquals(expectedMinimumPayment, persisted.minimumPayment());
        assertEquals(expectedTuition, persisted.balance());
        assertEquals(TuitionAccountStatus.PENDING, persisted.accountStatus());
        assertTrue(isPostgreSql());
    }

    @Test
    void deanRejectionReturnsSameRegistrationToDraftWithoutTuitionAccount() {
        fixture = createFixture(NORMAL_COST_PER_CREDIT);
        UUID registrationId = createAndSubmitRegistration(fixture);

        RegistrationResponse rejected = registrationService.rejectRegistration(
                fixture.dean,
                registrationId,
                remarks(REJECTION_REMARKS));

        Registration persisted = persistedRegistration(registrationId);
        assertEquals(registrationId, rejected.getId());
        assertEquals(registrationId, persisted.getId());
        assertEquals(RegistrationStatus.DRAFT, persisted.getStatus());
        assertEquals(REJECTION_REMARKS, persisted.getDeanRemark());
        assertTrue(tuitionAccountRepository
                .findByRegistrationId(registrationId).isEmpty());
    }

    @Test
    void applyingMinimumPaymentPersistsPartialAccountAndCompletesRegistration() {
        fixture = createFixture(NORMAL_COST_PER_CREDIT);
        UUID registrationId = createAndSubmitRegistration(fixture);
        RegistrationResponse approved = registrationService.approveRegistration(
                fixture.dean,
                registrationId,
                new DeanReviewRequest());
        assertEquals(RegistrationStatus.APPROVED, approved.getStatus());

        PersistedPaymentIds paymentIds = new TransactionTemplate(transactionManager)
                .execute(status -> {
                    entityManager.clear();
                    TuitionAccount account = tuitionAccountRepository
                            .findByRegistrationId(registrationId).orElseThrow();
                    BigDecimal minimumPayment = account.getMinimumPayment();
                    assertTrue(minimumPayment.compareTo(BigDecimal.ZERO) > 0);
                    assertTrue(minimumPayment.compareTo(account.getTotalDue()) < 0);

                    Payment payment = paymentRepository.save(Payment.builder()
                            .tuitionAccount(account)
                            .idempotencyKey("task57-" + UUID.randomUUID())
                            .appliedToAccount(false)
                            .amount(minimumPayment)
                            .paymentMethod(PaymentMethod.BANK_TRANSFER)
                            .status(PaymentStatus.VERIFIED)
                            .initiatedAt(LocalDateTime.now())
                            .expiresAt(LocalDateTime.now().plusDays(1))
                            .build());
                    entityManager.flush();
                    return new PersistedPaymentIds(
                            registrationId,
                            account.getId(),
                            payment.getId(),
                            minimumPayment,
                            account.getTotalDue(),
                            account.getBalance());
                });
        assertNotNull(paymentIds);
        log.info(
                "Using persisted minimum payment {} from total due {}",
                paymentIds.minimumPayment(),
                paymentIds.totalDue());

        assertTrue(tuitionAccountDomainService
                .updateTuitionAccountAndProcessRegistration(paymentIds.paymentId()));

        PersistedPaymentResult persisted = new TransactionTemplate(transactionManager)
                .execute(status -> {
                    entityManager.clear();
                    Registration registration = registrationRepository
                            .findById(paymentIds.registrationId()).orElseThrow();
                    TuitionAccount account = tuitionAccountRepository
                            .findByRegistrationId(paymentIds.registrationId()).orElseThrow();
                    Payment payment = paymentRepository.findById(paymentIds.paymentId())
                            .orElseThrow();
                    return new PersistedPaymentResult(
                            registration.getStatus(),
                            account.getId(),
                            account.getTotalPaid(),
                            account.getBalance(),
                            account.getTuitionAccountStatus(),
                            payment.getAppliedToAccount(),
                            payment.getAmount(),
                            account.getMinimumPayment(),
                            account.getTotalDue());
                });

        assertNotNull(persisted);
        assertEquals(RegistrationStatus.COMPLETED, persisted.registrationStatus());
        assertEquals(paymentIds.accountId(), persisted.accountId());
        assertEquals(paymentIds.minimumPayment(), persisted.totalPaid());
        assertEquals(paymentIds.minimumPayment(), persisted.paymentAmount());
        assertEquals(paymentIds.minimumPayment(), persisted.minimumPayment());
        assertEquals(paymentIds.totalDue(), persisted.totalDue());
        assertEquals(
                paymentIds.initialBalance().subtract(paymentIds.minimumPayment()),
                persisted.balance());
        assertEquals(TuitionAccountStatus.PARTIAL, persisted.accountStatus());
        assertTrue(persisted.paymentApplied());
        assertTrue(persisted.totalPaid().compareTo(persisted.minimumPayment()) >= 0);
        assertTrue(persisted.totalPaid().compareTo(persisted.totalDue()) < 0);
        assertTrue(persisted.balance().compareTo(BigDecimal.ZERO) > 0);
    }

    @Test
    void failedTuitionAccountInsertRollsBackRegistrationApproval() {
        fixture = createFixture(MAX_FEE_STRUCTURE_COST);
        UUID registrationId = createAndSubmitRegistration(fixture);
        assertEquals(
                RegistrationStatus.PENDING_DEAN,
                persistedRegistration(registrationId).getStatus());

        assertThrows(
                DataIntegrityViolationException.class,
                () -> registrationService.approveRegistration(
                        fixture.dean,
                        registrationId,
                        new DeanReviewRequest()));

        Registration persisted = persistedRegistration(registrationId);
        assertEquals(RegistrationStatus.PENDING_DEAN, persisted.getStatus());
        assertTrue(tuitionAccountRepository
                .findByRegistrationId(registrationId).isEmpty());
        assertTrue(isPostgreSql());
    }

    private UUID createAndSubmitRegistration(Fixture currentFixture) {
        RegistrationResponse draft = registrationService.createDraft(
                currentFixture.student, new CreateRegistrationRequest());
        currentFixture.registrationIds.add(draft.getId());

        AddCourseRequest addCourse = new AddCourseRequest();
        addCourse.setCourseId(currentFixture.courseId);
        registrationService.addCourse(
                currentFixture.student, draft.getId(), addCourse);

        RegistrationResponse submitted = registrationService.submitRegistration(
                currentFixture.student,
                draft.getId(),
                new SubmitRegistrationRequest());
        assertEquals(RegistrationStatus.PENDING_DEAN, submitted.getStatus());
        return draft.getId();
    }

    private Registration persistedRegistration(UUID registrationId) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            entityManager.clear();
            return registrationRepository.findById(registrationId).orElseThrow();
        });
    }

    private Fixture createFixture(BigDecimal costPerCreditUnit) {
        String unique = UUID.randomUUID().toString();
        return new TransactionTemplate(transactionManager).execute(status -> {
            assertTrue(isPostgreSql(), "This integration test requires PostgreSQL");
            assertTrue(
                    semesterRepository.findAll().stream()
                            .noneMatch(semester ->
                                    semester.getStatus() == SemesterStatus.ACTIVE),
                    "Refusing to alter or reuse an unrelated active semester");

            int creditUnits = Integer.parseInt(configValue("MIN_CREDIT_UNITS"));
            int maxCreditUnits = Integer.parseInt(configValue("MAX_CREDIT_UNITS"));
            int minPaymentPercentage =
                    Integer.parseInt(configValue("MIN_PAYMENT_PERCENTAGE"));
            assertTrue(creditUnits > 0 && creditUnits <= maxCreditUnits);
            assertTrue(minPaymentPercentage >= 0);

            _User student = userRepository.save(_User.builder()
                    .fullName("Task 57 Student " + unique)
                    .email("task57-student-" + unique + "@example.test")
                    .password("integration-test-password")
                    .userRole(UserRole.STUDENT)
                    .isActive(true)
                    .isBanned(false)
                    .build());
            _User dean = userRepository.save(_User.builder()
                    .fullName("Task 57 Dean " + unique)
                    .email("task57-dean-" + unique + "@example.test")
                    .password("integration-test-password")
                    .userRole(UserRole.DEAN)
                    .isActive(true)
                    .isBanned(false)
                    .build());
            Program program = programRepository.save(Program.builder()
                    .name("Task 57 Program " + unique)
                    .levelType(ProgramLevelType.UNDERGRADUATE)
                    .isActive(true)
                    .build());
            Department department = departmentRepository.save(
                    Department.builder()
                            .name("Task 57 Department " + unique)
                            .program(program)
                            .isActive(true)
                            .build());
            StudentProfile profile = studentProfileRepository.save(
                    StudentProfile.builder()
                            .user(student)
                            .matricNumber("T57-" + unique)
                            .program(program)
                            .department(department)
                            .level(100)
                            .enrollmentYear(2025)
                            .build());
            Semester semester = semesterRepository.save(Semester.builder()
                    .academicYear("Task57-" + unique)
                    .semesterType(SemesterType.FIRST)
                    .status(SemesterStatus.ACTIVE)
                    .build());
            Course course = courseRepository.save(Course.builder()
                    .courseCode("T57-" + unique)
                    .title("Lifecycle Integration Course")
                    .courseType(CourseType.COMPULSORY)
                    .level(profile.getLevel())
                    .creditUnits(creditUnits)
                    .department(department)
                    .semesterType(SemesterType.FIRST)
                    .isDepartmentRestricted(false)
                    .isActive(true)
                    .build());
            FeeStructure feeStructure = feeStructureRepository.save(
                    FeeStructure.builder()
                            .semester(semester)
                            .program(program)
                            .costPerCreditUnit(costPerCreditUnit)
                            .createdBy(dean)
                            .build());
            entityManager.flush();

            return new Fixture(
                    student,
                    dean,
                    program.getId(),
                    department.getId(),
                    student.getId(),
                    dean.getId(),
                    semester.getId(),
                    course.getId(),
                    feeStructure.getId(),
                    creditUnits,
                    minPaymentPercentage);
        });
    }

    private String configValue(String key) {
        return jdbcTemplate.queryForObject(
                "select config_value from system_config where config_key = ?",
                String.class,
                key);
    }

    private boolean isPostgreSql() {
        return "PostgreSQL".equals(jdbcTemplate.execute(
                (ConnectionCallback<String>) connection ->
                        connection.getMetaData().getDatabaseProductName()));
    }

    private DeanReviewRequest remarks(String value) {
        DeanReviewRequest request = new DeanReviewRequest();
        request.setRemarks(value);
        return request;
    }

    private record PersistedApproval(
            UUID registrationId,
            RegistrationStatus registrationStatus,
            UUID accountId,
            BigDecimal tuitionAmount,
            BigDecimal adminChargesTotal,
            BigDecimal waiverAmount,
            BigDecimal creditCarriedForward,
            BigDecimal totalDue,
            BigDecimal totalPaid,
            BigDecimal minimumPayment,
            BigDecimal balance,
            TuitionAccountStatus accountStatus) {
    }

    private record PersistedPaymentResult(
            RegistrationStatus registrationStatus,
            UUID accountId,
            BigDecimal totalPaid,
            BigDecimal balance,
            TuitionAccountStatus accountStatus,
            Boolean paymentApplied,
            BigDecimal paymentAmount,
            BigDecimal minimumPayment,
            BigDecimal totalDue) {
    }

    private record PersistedPaymentIds(
            UUID registrationId,
            UUID accountId,
            UUID paymentId,
            BigDecimal minimumPayment,
            BigDecimal totalDue,
            BigDecimal initialBalance) {
    }

    private static final class Fixture {

        private final _User student;
        private final _User dean;
        private final UUID programId;
        private final UUID departmentId;
        private final UUID studentId;
        private final UUID deanId;
        private final UUID semesterId;
        private final UUID courseId;
        private final UUID feeStructureId;
        private final int creditUnits;
        private final int minimumPaymentPercentage;
        private final List<UUID> registrationIds = new ArrayList<>();

        private Fixture(
                _User student,
                _User dean,
                UUID programId,
                UUID departmentId,
                UUID studentId,
                UUID deanId,
                UUID semesterId,
                UUID courseId,
                UUID feeStructureId,
                int creditUnits,
                int minimumPaymentPercentage) {
            this.student = student;
            this.dean = dean;
            this.programId = programId;
            this.departmentId = departmentId;
            this.studentId = studentId;
            this.deanId = deanId;
            this.semesterId = semesterId;
            this.courseId = courseId;
            this.feeStructureId = feeStructureId;
            this.creditUnits = creditUnits;
            this.minimumPaymentPercentage = minimumPaymentPercentage;
        }
    }
}
