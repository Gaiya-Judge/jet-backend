package com.kad.jet.registration.service;

import com.kad.jet.course.model.Course;
import com.kad.jet.course.model.CourseType;
import com.kad.jet.course.repository.CourseRepository;
import com.kad.jet.department.model.Department;
import com.kad.jet.department.repository.DepartmentRepository;
import com.kad.jet.finance.dto.CreateWaiverRequest;
import com.kad.jet.finance.dto.PaymentResponse;
import com.kad.jet.finance.dto.VerifyPaymentRequest;
import com.kad.jet.finance.model.AdminCharge;
import com.kad.jet.finance.model.CreditBalance;
import com.kad.jet.finance.model.FeeStructure;
import com.kad.jet.finance.model.Payment;
import com.kad.jet.finance.model.PaymentMethod;
import com.kad.jet.finance.model.PaymentStatus;
import com.kad.jet.finance.model.TuitionAccount;
import com.kad.jet.finance.model.TuitionAccountStatus;
import com.kad.jet.finance.model.Waiver;
import com.kad.jet.finance.repository.CreditBalanceRepository;
import com.kad.jet.finance.repository.AdminChargeRepository;
import com.kad.jet.finance.repository.FeeStructureRepository;
import com.kad.jet.finance.repository.PaymentRepository;
import com.kad.jet.finance.repository.TuitionAccountRepository;
import com.kad.jet.finance.repository.WaiverRepository;
import com.kad.jet.finance.service.PaymentService;
import com.kad.jet.finance.service.TuitionAccountDomainService;
import com.kad.jet.finance.service.WaiverService;
import com.kad.jet.program.model.Program;
import com.kad.jet.program.model.ProgramLevelType;
import com.kad.jet.program.repository.ProgramRepository;
import com.kad.jet.registration.dto.AddDropCourseRequest;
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
import com.kad.jet.report.dto.OutstandingBalanceEntry;
import com.kad.jet.report.dto.OutstandingBalanceReport;
import com.kad.jet.report.service.ReportServiceImp;
import com.kad.jet.semester.model.Semester;
import com.kad.jet.semester.model.SemesterStatus;
import com.kad.jet.semester.model.SemesterType;
import com.kad.jet.semester.repository.SemesterRepository;
import com.kad.jet.student.model.GradeImportLog;
import com.kad.jet.student.model.StudentGrade;
import com.kad.jet.student.model.StudentProfile;
import com.kad.jet.student.repository.GradeImportLogRepository;
import com.kad.jet.student.repository.StudentGradeRepository;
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
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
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
    @Autowired private PaymentService paymentService;
    @Autowired private ReportServiceImp reportService;
    @Autowired private RegistrationRepository registrationRepository;
    @Autowired private RegistrationItemRepository registrationItemRepository;
    @Autowired private TuitionAccountRepository tuitionAccountRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private CreditBalanceRepository creditBalanceRepository;
    @Autowired private AdminChargeRepository adminChargeRepository;
    @Autowired private WaiverRepository waiverRepository;
    @Autowired private WaiverService waiverService;
    @Autowired private SemesterRepository semesterRepository;
    @Autowired private FeeStructureRepository feeStructureRepository;
    @Autowired private StudentProfileRepository studentProfileRepository;
    @Autowired private StudentGradeRepository studentGradeRepository;
    @Autowired private GradeImportLogRepository gradeImportLogRepository;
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
                    jdbcTemplate.update(
                            "delete from notifications " +
                                    "where related_entity_type = 'TUITION_ACCOUNT' " +
                                    "and related_entity_id = ?",
                            value.getId());
                    Optional<Waiver> waiver =
                            waiverRepository.findByTuitionAccountId(value.getId());
                    waiver.ifPresent(waiverValue -> {
                        jdbcTemplate.update(
                                "delete from notifications " +
                                        "where related_entity_type = 'WAIVER' " +
                                        "and related_entity_id = ?",
                                waiverValue.getId());
                        waiverRepository.delete(waiverValue);
                    });
                    entityManager.flush();
                    paymentRepository.deleteAll(
                            paymentRepository.findByTuitionAccountId(value.getId()));
                    entityManager.flush();
                    tuitionAccountRepository.delete(value);
                    entityManager.flush();
                });

                registrationItemRepository.deleteAll(
                        registrationItemRepository.findByRegistrationId(registrationId));
                registrationRepository.deleteById(registrationId);
            }
            entityManager.flush();

            creditBalanceRepository.deleteAll(
                    creditBalanceRepository.findByStudentIdAndSourceSemesterId(
                            fixture.studentId, fixture.semesterId));
            if (fixture.carryoverCreditBalanceId != null) {
                creditBalanceRepository.deleteById(
                        fixture.carryoverCreditBalanceId);
            }
            for (UUID creditBalanceId
                    : fixture.additionalCarryoverCreditBalanceIds) {
                creditBalanceRepository.deleteById(creditBalanceId);
            }
            entityManager.flush();
            if (fixture.studentGradeId != null) {
                studentGradeRepository.deleteById(fixture.studentGradeId);
            }
            entityManager.flush();
            if (fixture.gradeImportLogId != null) {
                gradeImportLogRepository.deleteById(fixture.gradeImportLogId);
            }
            entityManager.flush();
            feeStructureRepository.deleteById(fixture.feeStructureId);
            for (UUID feeStructureId : fixture.additionalFeeStructureIds) {
                feeStructureRepository.deleteById(feeStructureId);
            }
            if (fixture.additionalCourseId != null) {
                courseRepository.deleteById(fixture.additionalCourseId);
            }
            for (UUID additionalCourseId : fixture.additionalCourseIds) {
                courseRepository.deleteById(additionalCourseId);
            }
            courseRepository.deleteById(fixture.courseId);
            entityManager.flush();
            studentProfileRepository.deleteById(fixture.studentId);
            departmentRepository.deleteById(fixture.departmentId);
            programRepository.deleteById(fixture.programId);

            adminChargeRepository.deleteAll(
                    adminChargeRepository.findBySemesterId(fixture.semesterId));
            for (UUID semesterId : fixture.additionalSemesterIds) {
                adminChargeRepository.deleteAll(
                        adminChargeRepository.findBySemesterId(semesterId));
            }

            if (fixture.carryoverSemesterId != null) {
                semesterRepository.deleteById(fixture.carryoverSemesterId);
            }
            for (UUID semesterId : fixture.additionalSemesterIds) {
                semesterRepository.deleteById(semesterId);
            }
            semesterRepository.deleteById(fixture.semesterId);
            entityManager.flush();

            userRepository.deleteById(fixture.studentId);
            userRepository.deleteById(fixture.deanId);
            userRepository.deleteById(fixture.registrarId);
            if (fixture.waiverApproverId != null) {
                userRepository.deleteById(fixture.waiverApproverId);
            }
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
    void failedCarryoverUsesPriorSemesterCreditWhenDeanApprovesRegistration() {
        fixture = createFixture(NORMAL_COST_PER_CREDIT);
        BigDecimal creditAmount = new BigDecimal("100.00");
        BigDecimal expectedTuition = NORMAL_COST_PER_CREDIT
                .multiply(BigDecimal.valueOf(fixture.creditUnits));
        assertTrue(creditAmount.compareTo(expectedTuition) < 0);

        CarryoverFixture carryoverFixture = createCarryoverFixture(
                fixture, creditAmount);
        fixture.carryoverSemesterId = carryoverFixture.semesterId();
        fixture.gradeImportLogId = carryoverFixture.gradeImportLogId();
        fixture.studentGradeId = carryoverFixture.studentGradeId();
        fixture.carryoverCreditBalanceId = carryoverFixture.creditBalanceId();

        SemesterStatus priorSemesterStatus =
                new TransactionTemplate(transactionManager).execute(status -> {
                    entityManager.clear();
                    return semesterRepository.findById(
                                    carryoverFixture.semesterId())
                            .orElseThrow()
                            .getStatus();
                });
        assertEquals(SemesterStatus.CLOSED, priorSemesterStatus);

        RegistrationResponse draft = registrationService.createDraft(
                fixture.student, new CreateRegistrationRequest());
        fixture.registrationIds.add(draft.getId());

        List<PersistedRegistrationItem> draftItems =
                persistedRegistrationItems(draft.getId());
        assertEquals(1, draftItems.size());
        assertMandatoryCarryover(draftItems.get(0));
        assertEquals(fixture.creditUnits, draftItems.get(0).creditUnits());

        PersistedCarryoverCredit creditBeforeApproval =
                new TransactionTemplate(transactionManager).execute(status -> {
                    entityManager.clear();
                    CreditBalance credit = creditBalanceRepository
                            .findById(carryoverFixture.creditBalanceId())
                            .orElseThrow();
                    return new PersistedCarryoverCredit(
                            credit.getId(),
                            credit.getSourceSemester().getId(),
                            credit.getAmount(),
                            credit.getIsApplied(),
                            credit.getAppliedAt());
                });
        assertFalse(Boolean.TRUE.equals(creditBeforeApproval.applied()));
        assertNull(creditBeforeApproval.appliedAt());

        ResponseStatusException removeRejected = assertThrows(
                ResponseStatusException.class,
                () -> registrationService.removeCourse(
                        fixture.student,
                        draft.getId(),
                        fixture.courseId,
                        null));
        assertEquals(HttpStatus.BAD_REQUEST, removeRejected.getStatusCode());

        List<PersistedRegistrationItem> itemsAfterRejectedRemoval =
                persistedRegistrationItems(draft.getId());
        assertEquals(1, itemsAfterRejectedRemoval.size());
        assertMandatoryCarryover(itemsAfterRejectedRemoval.get(0));

        RegistrationResponse submitted = registrationService.submitRegistration(
                fixture.student,
                draft.getId(),
                new SubmitRegistrationRequest());
        assertEquals(RegistrationStatus.PENDING_DEAN, submitted.getStatus());

        registrationService.approveRegistration(
                fixture.dean, draft.getId(), new DeanReviewRequest());

        PersistedCarryoverApproval persisted =
                persistedCarryoverApproval(draft.getId(), fixture);
        assertEquals(RegistrationStatus.APPROVED, persisted.registrationStatus());
        assertEquals(fixture.creditUnits, persisted.totalCreditUnits());
        assertEquals(1, persisted.items().size());
        assertMandatoryCarryover(persisted.items().get(0));
        assertEquals(fixture.creditUnits, persisted.items().get(0).creditUnits());

        assertMoneyEquals(expectedTuition, persisted.tuitionAmount());
        assertMoneyEquals(creditAmount, persisted.creditCarriedForward());
        assertMoneyEquals(
                expectedTuition.subtract(creditAmount), persisted.totalDue());
        assertMoneyEquals(BigDecimal.ZERO, persisted.totalPaid());

        assertEquals(1, persisted.credits().size());
        PersistedCarryoverCredit credit = persisted.credits().get(0);
        assertEquals(carryoverFixture.creditBalanceId(), credit.id());
        assertEquals(carryoverFixture.semesterId(), credit.sourceSemesterId());
        assertMoneyEquals(creditAmount, credit.amount());
        assertTrue(Boolean.TRUE.equals(credit.applied()));
        assertNotNull(credit.appliedAt());

        assertTrue(persisted.payments().isEmpty());
        assertMoneyEquals(
                BigDecimal.ZERO,
                persisted.payments().stream()
                        .map(PersistedPaymentSnapshot::amount)
                        .reduce(BigDecimal.ZERO, BigDecimal::add));
        assertTrue(isPostgreSql());
    }

    @Test
    void deanApprovalAggregatesMultipleUnappliedPriorSemesterCredits() {
        fixture = createFixture(NORMAL_COST_PER_CREDIT);
        BigDecimal firstCreditAmount = new BigDecimal("125.00");
        BigDecimal secondCreditAmount = new BigDecimal("275.00");
        BigDecimal combinedCreditAmount =
                firstCreditAmount.add(secondCreditAmount);
        BigDecimal expectedTuition = NORMAL_COST_PER_CREDIT
                .multiply(BigDecimal.valueOf(fixture.creditUnits));
        assertTrue(firstCreditAmount.compareTo(expectedTuition) < 0);
        assertTrue(secondCreditAmount.compareTo(expectedTuition) < 0);
        assertTrue(combinedCreditAmount.compareTo(expectedTuition) < 0);

        CarryoverFixture carryoverFixture = createCarryoverFixture(
                fixture, firstCreditAmount);
        fixture.carryoverSemesterId = carryoverFixture.semesterId();
        fixture.gradeImportLogId = carryoverFixture.gradeImportLogId();
        fixture.studentGradeId = carryoverFixture.studentGradeId();
        fixture.carryoverCreditBalanceId = carryoverFixture.creditBalanceId();
        UUID secondCreditId = createAdditionalCarryoverCredit(
                fixture, carryoverFixture.semesterId(), secondCreditAmount);

        SemesterStatus priorSemesterStatus =
                new TransactionTemplate(transactionManager).execute(status -> {
                    entityManager.clear();
                    return semesterRepository.findById(
                                    carryoverFixture.semesterId())
                            .orElseThrow()
                            .getStatus();
                });
        assertEquals(SemesterStatus.CLOSED, priorSemesterStatus);

        List<PersistedCarryoverCredit> creditsBeforeApproval =
                persistedCarryoverCredits(fixture);
        assertEquals(2, creditsBeforeApproval.size());
        List<UUID> originalCreditIds = creditsBeforeApproval.stream()
                .map(PersistedCarryoverCredit::id)
                .sorted()
                .toList();
        assertEquals(
                List.of(carryoverFixture.creditBalanceId(), secondCreditId)
                        .stream()
                        .sorted()
                        .toList(),
                originalCreditIds);
        assertEquals(
                2L,
                originalCreditIds.stream().distinct().count());
        for (PersistedCarryoverCredit credit : creditsBeforeApproval) {
            assertEquals(carryoverFixture.semesterId(), credit.sourceSemesterId());
            assertEquals(Boolean.FALSE, credit.applied());
            assertNull(credit.appliedAt());
        }

        RegistrationResponse draft = registrationService.createDraft(
                fixture.student, new CreateRegistrationRequest());
        fixture.registrationIds.add(draft.getId());
        List<PersistedRegistrationItem> draftItems =
                persistedRegistrationItems(draft.getId());
        assertEquals(1, draftItems.size());
        assertMandatoryCarryover(draftItems.get(0));
        assertEquals(fixture.creditUnits, draftItems.get(0).creditUnits());

        RegistrationResponse submitted = registrationService.submitRegistration(
                fixture.student,
                draft.getId(),
                new SubmitRegistrationRequest());
        assertEquals(RegistrationStatus.PENDING_DEAN, submitted.getStatus());
        registrationService.approveRegistration(
                fixture.dean, draft.getId(), new DeanReviewRequest());

        PersistedReportFinancialState persisted =
                persistedReportFinancialState(draft.getId(), fixture);
        assertEquals(2, persisted.credits().size());
        List<UUID> persistedCreditIds = persisted.credits().stream()
                .map(PersistedCarryoverCredit::id)
                .sorted()
                .toList();
        assertEquals(originalCreditIds, persistedCreditIds);
        assertEquals(
                2L,
                persistedCreditIds.stream().distinct().count());
        for (PersistedCarryoverCredit credit : persisted.credits()) {
            assertEquals(carryoverFixture.semesterId(), credit.sourceSemesterId());
            assertEquals(Boolean.TRUE, credit.applied());
            assertNotNull(credit.appliedAt());
        }
        PersistedCarryoverCredit persistedFirstCredit =
                persisted.credits().stream()
                        .filter(credit -> credit.id()
                                .equals(carryoverFixture.creditBalanceId()))
                        .findFirst()
                        .orElseThrow();
        PersistedCarryoverCredit persistedSecondCredit =
                persisted.credits().stream()
                        .filter(credit -> credit.id().equals(secondCreditId))
                        .findFirst()
                        .orElseThrow();
        assertMoneyEquals(firstCreditAmount, persistedFirstCredit.amount());
        assertMoneyEquals(secondCreditAmount, persistedSecondCredit.amount());

        assertMoneyEquals(expectedTuition, persisted.tuitionAmount());
        assertMoneyEquals(BigDecimal.ZERO, persisted.adminChargesTotal());
        assertMoneyEquals(BigDecimal.ZERO, persisted.waiverAmount());
        assertMoneyEquals(
                combinedCreditAmount, persisted.creditCarriedForward());
        assertTrue(combinedCreditAmount.compareTo(
                persisted.tuitionAmount().add(persisted.adminChargesTotal())) < 0);
        BigDecimal expectedTotalDue = persisted.tuitionAmount()
                .add(persisted.adminChargesTotal())
                .subtract(combinedCreditAmount);
        assertMoneyEquals(expectedTotalDue, persisted.totalDue());
        assertMoneyEquals(BigDecimal.ZERO, persisted.totalPaid());
        assertTrue(persisted.payments().isEmpty());
        assertTrue(isPostgreSql());
    }

    @Test
    void excessCreditIsAppliedAndRemainingCreditCanFundNextSemester() {
        fixture = createFixture(BigDecimal.ONE);
        UUID registrationId = createRegistrationWithCarryoverCredits(
                fixture, List.of(new BigDecimal("30000.00")));
        configureGrossCharges(
                fixture, registrationId, new BigDecimal("24000.00"));

        RegistrationResponse approved = registrationService.approveRegistration(
                fixture.dean, registrationId, new DeanReviewRequest());
        assertEquals(RegistrationStatus.PENDING_REGISTRAR, approved.getStatus());

        PersistedCarryoverApproval firstApproval =
                persistedCarryoverApproval(registrationId, fixture);
        assertMoneyEquals(new BigDecimal("24000.00"),
                firstApproval.creditCarriedForward());
        assertMoneyEquals(BigDecimal.ZERO, firstApproval.totalDue());
        assertEquals(TuitionAccountStatus.PAID,
                tuitionAccountRepository.findByRegistrationId(registrationId)
                        .orElseThrow().getTuitionAccountStatus());

        PersistedCarryoverCredit consumedCredit = firstApproval.credits().stream()
                .filter(credit -> credit.id()
                        .equals(fixture.carryoverCreditBalanceId))
                .findFirst()
                .orElseThrow();
        assertMoneyEquals(new BigDecimal("24000.00"), consumedCredit.amount());
        assertEquals(Boolean.TRUE, consumedCredit.applied());

        PersistedCarryoverCredit remainder = firstApproval.credits().stream()
                .filter(credit -> !credit.id()
                        .equals(fixture.carryoverCreditBalanceId))
                .findFirst()
                .orElseThrow();
        assertMoneyEquals(new BigDecimal("6000.00"), remainder.amount());
        assertEquals(Boolean.FALSE, remainder.applied());
        assertNotNull(remainder.id());
        fixture.additionalCarryoverCreditBalanceIds.add(remainder.id());

        RegistrationResponse cleared = registrationService.clearRegistration(
                fixture.registrar, registrationId);
        assertEquals(RegistrationStatus.COMPLETED, cleared.getStatus());

        UUID nextRegistrationId = createFollowingSemesterRegistration(
                fixture, new BigDecimal("10000.00"));
        RegistrationResponse nextApproved = registrationService.approveRegistration(
                fixture.dean, nextRegistrationId, new DeanReviewRequest());
        assertEquals(RegistrationStatus.APPROVED, nextApproved.getStatus());

        TuitionAccount nextAccount = tuitionAccountRepository
                .findByRegistrationId(nextRegistrationId).orElseThrow();
        assertMoneyEquals(new BigDecimal("6000.00"),
                nextAccount.getCreditCarriedForward());
        assertMoneyEquals(new BigDecimal("4000.00"), nextAccount.getTotalDue());
        CreditBalance usedRemainder = creditBalanceRepository
                .findById(remainder.id()).orElseThrow();
        assertEquals(Boolean.TRUE, usedRemainder.getIsApplied());
        assertMoneyEquals(new BigDecimal("6000.00"), usedRemainder.getAmount());
        assertTrue(isPostgreSql());
    }

    @Test
    void multipleCreditsAreConsumedOldestFirstAndPartialCreditIsSplit() {
        fixture = createFixture(BigDecimal.ONE);
        UUID registrationId = createRegistrationWithCarryoverCredits(
                fixture,
                List.of(new BigDecimal("20000.00"), new BigDecimal("10000.00")));
        UUID firstCreditId = fixture.carryoverCreditBalanceId;
        UUID secondCreditId = fixture.additionalCarryoverCreditBalanceIds.get(0);
        setCreditCreatedAt(
                firstCreditId, LocalDateTime.of(2020, 1, 1, 0, 0));
        setCreditCreatedAt(
                secondCreditId, LocalDateTime.of(2021, 1, 1, 0, 0));
        configureGrossCharges(
                fixture, registrationId, new BigDecimal("24000.00"));

        registrationService.approveRegistration(
                fixture.dean, registrationId, new DeanReviewRequest());

        PersistedCarryoverApproval persisted =
                persistedCarryoverApproval(registrationId, fixture);
        assertMoneyEquals(new BigDecimal("24000.00"),
                persisted.creditCarriedForward());
        assertMoneyEquals(BigDecimal.ZERO, persisted.totalDue());
        PersistedCarryoverCredit first = persisted.credits().stream()
                .filter(credit -> credit.id().equals(firstCreditId))
                .findFirst()
                .orElseThrow();
        PersistedCarryoverCredit second = persisted.credits().stream()
                .filter(credit -> credit.id().equals(secondCreditId))
                .findFirst()
                .orElseThrow();
        assertMoneyEquals(new BigDecimal("20000.00"), first.amount());
        assertEquals(Boolean.TRUE, first.applied());
        assertMoneyEquals(new BigDecimal("4000.00"), second.amount());
        assertEquals(Boolean.TRUE, second.applied());
        PersistedCarryoverCredit remainder = persisted.credits().stream()
                .filter(credit -> !credit.id().equals(firstCreditId)
                        && !credit.id().equals(secondCreditId))
                .findFirst()
                .orElseThrow();
        assertMoneyEquals(new BigDecimal("6000.00"), remainder.amount());
        assertEquals(Boolean.FALSE, remainder.applied());
        fixture.additionalCarryoverCreditBalanceIds.add(remainder.id());
        assertEquals(3, persisted.credits().size());
        assertTrue(isPostgreSql());
    }

    @Test
    void exactCreditConsumptionDoesNotCreateRemainderRecord() {
        fixture = createFixture(BigDecimal.ONE);
        UUID registrationId = createRegistrationWithCarryoverCredits(
                fixture, List.of(new BigDecimal("24000.00")));
        configureGrossCharges(
                fixture, registrationId, new BigDecimal("24000.00"));

        registrationService.approveRegistration(
                fixture.dean, registrationId, new DeanReviewRequest());

        PersistedCarryoverApproval persisted =
                persistedCarryoverApproval(registrationId, fixture);
        assertMoneyEquals(new BigDecimal("24000.00"),
                persisted.creditCarriedForward());
        assertMoneyEquals(BigDecimal.ZERO, persisted.totalDue());
        assertEquals(1, persisted.credits().size());
        assertEquals(Boolean.TRUE, persisted.credits().get(0).applied());
        assertMoneyEquals(new BigDecimal("24000.00"),
                persisted.credits().get(0).amount());
        assertTrue(isPostgreSql());
    }

    @Test
    void creditsBelowGrossChargesAreFullyAppliedWithoutChangingGrossCalculation() {
        fixture = createFixture(BigDecimal.ONE);
        UUID registrationId = createRegistrationWithCarryoverCredits(
                fixture,
                List.of(new BigDecimal("125.00"), new BigDecimal("275.00")));
        configureGrossCharges(
                fixture, registrationId, new BigDecimal("24000.00"));

        registrationService.approveRegistration(
                fixture.dean, registrationId, new DeanReviewRequest());

        PersistedCarryoverApproval persisted =
                persistedCarryoverApproval(registrationId, fixture);
        assertMoneyEquals(new BigDecimal("400.00"),
                persisted.creditCarriedForward());
        assertMoneyEquals(new BigDecimal("23600.00"), persisted.totalDue());
        assertTrue(persisted.credits().stream()
                .allMatch(credit -> Boolean.TRUE.equals(credit.applied())));
        assertEquals(2, persisted.credits().size());
        assertTrue(isPostgreSql());
    }

    @Test
    void tuitionEstimateMatchesAppliedAndRemainingCreditAtApproval() {
        fixture = createFixture(BigDecimal.ONE);
        UUID registrationId = createRegistrationWithCarryoverCredits(
                fixture, List.of(new BigDecimal("30000.00")));
        configureGrossCharges(
                fixture, registrationId, new BigDecimal("24000.00"));

        var estimate = registrationService.getTuitionEstimate(
                fixture.student, registrationId);
        assertMoneyEquals(new BigDecimal("24000.00"),
                estimate.getCreditCarriedForward());
        assertMoneyEquals(new BigDecimal("6000.00"),
                estimate.getRemainingCredit());
        assertMoneyEquals(BigDecimal.ZERO, estimate.getEstimatedTotal());
        assertMoneyEquals(BigDecimal.ZERO, estimate.getMinimumPayment());

        registrationService.approveRegistration(
                fixture.dean, registrationId, new DeanReviewRequest());
        PersistedCarryoverApproval persisted =
                persistedCarryoverApproval(registrationId, fixture);
        assertMoneyEquals(estimate.getCreditCarriedForward(),
                persisted.creditCarriedForward());
        assertMoneyEquals(estimate.getEstimatedTotal(), persisted.totalDue());
        assertMoneyEquals(estimate.getMinimumPayment(),
                persisted.minimumPayment());
        PersistedCarryoverCredit remainder = persisted.credits().stream()
                .filter(credit -> !Boolean.TRUE.equals(credit.applied()))
                .findFirst()
                .orElseThrow();
        assertMoneyEquals(estimate.getRemainingCredit(), remainder.amount());
        fixture.additionalCarryoverCreditBalanceIds.add(remainder.id());
        assertTrue(isPostgreSql());
    }

    @Test
    void creditAdjustedPartialPaymentIsReflectedInOutstandingBalanceReport() {
        fixture = createFixture(NORMAL_COST_PER_CREDIT);
        BigDecimal creditAmount = new BigDecimal("100.00");
        BigDecimal expectedTuition = NORMAL_COST_PER_CREDIT
                .multiply(BigDecimal.valueOf(fixture.creditUnits));
        assertTrue(creditAmount.compareTo(expectedTuition) < 0);

        CarryoverFixture carryoverFixture = createCarryoverFixture(
                fixture, creditAmount);
        fixture.carryoverSemesterId = carryoverFixture.semesterId();
        fixture.gradeImportLogId = carryoverFixture.gradeImportLogId();
        fixture.studentGradeId = carryoverFixture.studentGradeId();
        fixture.carryoverCreditBalanceId = carryoverFixture.creditBalanceId();

        RegistrationResponse draft = registrationService.createDraft(
                fixture.student, new CreateRegistrationRequest());
        fixture.registrationIds.add(draft.getId());
        List<PersistedRegistrationItem> draftItems =
                persistedRegistrationItems(draft.getId());
        assertEquals(1, draftItems.size());
        assertMandatoryCarryover(draftItems.get(0));

        RegistrationResponse submitted = registrationService.submitRegistration(
                fixture.student,
                draft.getId(),
                new SubmitRegistrationRequest());
        assertEquals(RegistrationStatus.PENDING_DEAN, submitted.getStatus());
        registrationService.approveRegistration(
                fixture.dean, draft.getId(), new DeanReviewRequest());

        PersistedReportFinancialState beforePayment =
                persistedReportFinancialState(draft.getId(), fixture);
        assertEquals(1, beforePayment.credits().size());
        PersistedCarryoverCredit appliedCredit =
                beforePayment.credits().get(0);
        assertEquals(carryoverFixture.creditBalanceId(), appliedCredit.id());
        assertEquals(carryoverFixture.semesterId(), appliedCredit.sourceSemesterId());
        assertMoneyEquals(creditAmount, appliedCredit.amount());
        assertTrue(Boolean.TRUE.equals(appliedCredit.applied()));
        assertNotNull(appliedCredit.appliedAt());
        assertMoneyEquals(expectedTuition, beforePayment.tuitionAmount());
        assertMoneyEquals(BigDecimal.ZERO, beforePayment.adminChargesTotal());
        assertMoneyEquals(BigDecimal.ZERO, beforePayment.waiverAmount());
        assertMoneyEquals(creditAmount, beforePayment.creditCarriedForward());

        BigDecimal expectedTotalDue = beforePayment.tuitionAmount()
                .add(beforePayment.adminChargesTotal())
                .subtract(beforePayment.waiverAmount())
                .subtract(creditAmount);
        assertMoneyEquals(expectedTotalDue, beforePayment.totalDue());
        assertMoneyEquals(BigDecimal.ZERO, beforePayment.totalPaid());

        BigDecimal amountAboveMinimum = beforePayment.totalDue()
                .subtract(beforePayment.minimumPayment());
        assertTrue(amountAboveMinimum.compareTo(BigDecimal.ZERO) > 0,
                "The configured minimum payment must permit a partial payment");
        BigDecimal paymentAmount = beforePayment.minimumPayment()
                .add(amountAboveMinimum.divide(
                        BigDecimal.valueOf(2), 2, RoundingMode.DOWN));
        assertTrue(paymentAmount.compareTo(beforePayment.minimumPayment()) >= 0);
        assertTrue(paymentAmount.compareTo(beforePayment.totalDue()) < 0);

        _User bursar = createBursar(fixture);
        UUID pendingPaymentId = persistPendingBankTransfer(
                beforePayment.accountId(), paymentAmount);

        PaymentResponse verifiedPayment = paymentService.verifyBankTransfer(
                bursar, pendingPaymentId, new VerifyPaymentRequest());
        assertEquals(PaymentStatus.VERIFIED, verifiedPayment.getStatus());
        assertTrue(Boolean.TRUE.equals(verifiedPayment.getAppliedToAccount()));
        assertEquals(bursar.getId(), verifiedPayment.getVerifiedBy());
        assertNotNull(verifiedPayment.getVerifiedAt());

        PersistedReportFinancialState persisted =
                persistedReportFinancialState(draft.getId(), fixture);
        assertEquals(1, persisted.credits().size());
        PersistedCarryoverCredit persistedCredit = persisted.credits().get(0);
        assertEquals(appliedCredit.id(), persistedCredit.id());
        assertEquals(carryoverFixture.semesterId(), persistedCredit.sourceSemesterId());
        assertMoneyEquals(creditAmount, persistedCredit.amount());
        assertTrue(Boolean.TRUE.equals(persistedCredit.applied()));
        assertNotNull(persistedCredit.appliedAt());

        assertEquals(beforePayment.accountId(), persisted.accountId());
        assertMoneyEquals(expectedTuition, persisted.tuitionAmount());
        assertMoneyEquals(creditAmount, persisted.creditCarriedForward());
        assertMoneyEquals(expectedTotalDue, persisted.totalDue());
        assertMoneyEquals(paymentAmount, persisted.totalPaid());
        assertMoneyEquals(
                persisted.totalDue().subtract(persisted.totalPaid()),
                persisted.balance());
        assertTrue(persisted.balance().compareTo(BigDecimal.ZERO) > 0);
        assertEquals(TuitionAccountStatus.PARTIAL, persisted.accountStatus());
        assertEquals(1, persisted.payments().size());
        PersistedPaymentSnapshot persistedPayment = persisted.payments().get(0);
        assertEquals(pendingPaymentId, persistedPayment.id());
        assertMoneyEquals(paymentAmount, persistedPayment.amount());
        assertEquals(PaymentStatus.VERIFIED, persistedPayment.status());
        assertTrue(Boolean.TRUE.equals(persistedPayment.appliedToAccount()));
        assertMoneyEquals(
                persisted.totalPaid(),
                persisted.payments().stream()
                        .map(PersistedPaymentSnapshot::amount)
                        .reduce(BigDecimal.ZERO, BigDecimal::add));

        OutstandingBalanceReport report = new TransactionTemplate(transactionManager)
                .execute(status -> reportService.getOutstandingBalances(bursar));
        List<OutstandingBalanceEntry> studentEntries = report.getEntries().stream()
                .filter(entry -> fixture.studentId.equals(entry.getStudentId()))
                .toList();
        assertEquals(1, studentEntries.size());
        OutstandingBalanceEntry studentEntry = studentEntries.get(0);
        assertMoneyEquals(persisted.totalDue(), studentEntry.getTotalDue());
        assertMoneyEquals(persisted.totalPaid(), studentEntry.getTotalPaid());
        assertMoneyEquals(persisted.balance(), studentEntry.getBalance());
        assertTrue(studentEntry.getBalance().compareTo(BigDecimal.ZERO) > 0);

        BigDecimal reportedOutstanding = report.getEntries().stream()
                .map(OutstandingBalanceEntry::getBalance)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertMoneyEquals(reportedOutstanding, report.getTotalOutstandingAmount());
        assertEquals(
                report.getEntries().size(),
                report.getTotalStudentsWithBalance().intValue());
        assertTrue(report.getEntries().stream()
                .allMatch(entry -> entry.getBalance().compareTo(BigDecimal.ZERO) > 0));
        assertTrue(isPostgreSql());
    }

    @Test
    void droppingAndReaddingCourseReconcilesPersistedCreditWithoutChangingPayment() {
        fixture = createFixture(NORMAL_COST_PER_CREDIT);
        assertTrue(
                fixture.creditUnits < Integer.parseInt(configValue("MAX_CREDIT_UNITS")),
                "The configured maximum must allow a second course unit");
        fixture.additionalCourseId = createCourse(fixture, 1);
        openAddDropWindow(fixture.semesterId);

        UUID registrationId = createAndSubmitRegistration(
                fixture, fixture.courseId, fixture.additionalCourseId);
        List<RegistrationItem> registeredItems =
                new TransactionTemplate(transactionManager).execute(status -> {
                    entityManager.clear();
                    return registrationItemRepository
                            .findByRegistrationId(registrationId);
                });
        assertEquals(2, registeredItems.size());
        assertTrue(registeredItems.stream().allMatch(item ->
                Boolean.FALSE.equals(item.getIsCarryOver())
                        && Boolean.TRUE.equals(item.getIsDroppable())));
        registrationService.approveRegistration(
                fixture.dean, registrationId, new DeanReviewRequest());

        PersistedAddDropPayment payment = new TransactionTemplate(transactionManager)
                .execute(status -> {
                    entityManager.clear();
                    TuitionAccount account = tuitionAccountRepository
                            .findByRegistrationId(registrationId).orElseThrow();
                    BigDecimal paymentAmount = account.getTotalDue();
                    Payment savedPayment = paymentRepository.save(Payment.builder()
                            .tuitionAccount(account)
                            .idempotencyKey("task57-add-drop-" + UUID.randomUUID())
                            .appliedToAccount(false)
                            .amount(paymentAmount)
                            .paymentMethod(PaymentMethod.BANK_TRANSFER)
                            .status(PaymentStatus.VERIFIED)
                            .initiatedAt(LocalDateTime.now())
                            .expiresAt(LocalDateTime.now().plusDays(1))
                            .build());
                    entityManager.flush();
                    return new PersistedAddDropPayment(
                            savedPayment.getId(),
                            account.getTuitionAmount(),
                            account.getTotalDue(),
                            paymentAmount);
                });
        assertNotNull(payment);
        assertTrue(payment.paymentAmount().compareTo(payment.originalTuition()) >= 0);
        assertTrue(tuitionAccountDomainService
                .updateTuitionAccountAndProcessRegistration(payment.paymentId()));
        registrationService.clearRegistration(fixture.registrar, registrationId);

        PersistedAddDropFinancialState fundedState = persistedAddDropFinancialState(
                registrationId, fixture.studentId, fixture.semesterId);
        assertEquals(payment.originalTuition(), fundedState.tuitionAmount());
        assertEquals(payment.originalTotalDue(), fundedState.totalDue());
        assertEquals(payment.paymentAmount(), fundedState.totalPaid());
        assertTrue(fundedState.credits().isEmpty());
        assertEquals(1, fundedState.payments().size());
        assertEquals(payment.paymentAmount(), paymentTotal(fundedState));

        BigDecimal expectedReducedTuition = payment.originalTuition()
                .subtract(NORMAL_COST_PER_CREDIT);
        registrationService.dropCourseDuringAddDrop(
                fixture.student, registrationId, fixture.additionalCourseId, null);

        PersistedAddDropFinancialState droppedState = persistedAddDropFinancialState(
                registrationId, fixture.studentId, fixture.semesterId);
        assertEquals(expectedReducedTuition, droppedState.tuitionAmount());
        assertEquals(payment.paymentAmount(), droppedState.totalPaid());
        assertEquals(fundedState.payments(), droppedState.payments());
        assertEquals(paymentTotal(fundedState), paymentTotal(droppedState));
        assertEquals(1, droppedState.credits().size());
        PersistedCreditSnapshot generatedCredit = droppedState.credits().get(0);
        assertEquals(fixture.semesterId, generatedCredit.sourceSemesterId());
        assertFalse(Boolean.TRUE.equals(generatedCredit.applied()));
        assertEquals(
                droppedState.totalPaid().subtract(droppedState.totalDue()),
                generatedCredit.amount());
        assertTrue(generatedCredit.amount().compareTo(BigDecimal.ZERO) > 0);

        AddDropCourseRequest readdRequest = new AddDropCourseRequest();
        readdRequest.setCourseId(fixture.additionalCourseId);
        registrationService.addCourseDuringAddDrop(
                fixture.student, registrationId, readdRequest);

        PersistedAddDropFinancialState readdedState = persistedAddDropFinancialState(
                registrationId, fixture.studentId, fixture.semesterId);
        assertEquals(payment.originalTuition(), readdedState.tuitionAmount());
        assertEquals(payment.originalTotalDue(), readdedState.totalDue());
        assertEquals(fundedState.totalPaid(), readdedState.totalPaid());
        assertEquals(fundedState.payments(), readdedState.payments());
        assertEquals(paymentTotal(fundedState), paymentTotal(readdedState));
        assertEquals(1, readdedState.credits().size());
        assertEquals(generatedCredit.id(), readdedState.credits().get(0).id());
        assertEquals(0, readdedState.credits().get(0).amount().compareTo(BigDecimal.ZERO));
        assertFalse(Boolean.TRUE.equals(readdedState.credits().get(0).applied()));
    }

    @Test
    void sequentialCourseDropsReconcilePartialPaymentAgainstPersistedWaiver() {
        fixture = createFixture(NORMAL_COST_PER_CREDIT);
        assertTrue(
                fixture.creditUnits + 2
                        <= Integer.parseInt(configValue("MAX_CREDIT_UNITS")),
                "The configured maximum must allow two additional course units");
        UUID firstAdditionalCourseId = createCourse(fixture, 1);
        fixture.additionalCourseIds.add(firstAdditionalCourseId);
        UUID secondAdditionalCourseId = createCourse(fixture, 1);
        fixture.additionalCourseIds.add(secondAdditionalCourseId);
        openAddDropWindow(fixture.semesterId);

        UUID registrationId = createAndSubmitRegistration(
                fixture,
                fixture.courseId,
                firstAdditionalCourseId,
                secondAdditionalCourseId);
        registrationService.approveRegistration(
                fixture.dean, registrationId, new DeanReviewRequest());
        _User bursar = createBursar(fixture);

        int waiverPercentage = Math.min(
                40, fixture.minimumPaymentPercentage - 1);
        assertTrue(
                waiverPercentage >= 1,
                "The configured minimum must allow a valid waiver percentage");

        PersistedWaiverAddDropState approvedState =
                persistedWaiverAddDropState(registrationId, fixture);
        assertEquals(3, approvedState.items().size());
        assertTrue(approvedState.items().stream()
                .anyMatch(item -> item.courseId().equals(firstAdditionalCourseId)));
        assertTrue(approvedState.items().stream()
                .anyMatch(item -> item.courseId().equals(secondAdditionalCourseId)));
        assertTrue(approvedState.items().stream()
                .allMatch(item -> Boolean.FALSE.equals(item.isCarryOver())
                        && Boolean.TRUE.equals(item.isDroppable())));
        assertTrue(approvedState.items().stream()
                .filter(item -> item.courseId().equals(firstAdditionalCourseId)
                        || item.courseId().equals(secondAdditionalCourseId))
                .allMatch(item -> item.creditUnits() == 1));
        CreateWaiverRequest waiverRequest = new CreateWaiverRequest();
        waiverRequest.setTuitionAccountId(approvedState.accountId());
        waiverRequest.setAllowedPaymentPercentage(waiverPercentage);
        waiverRequest.setReason("Task 57 integration-test waiver");
        waiverService.applyWaiver(bursar, waiverRequest);

        PersistedWaiverSnapshot persistedWaiver =
                persistedWaiverSnapshot(approvedState.accountId());
        assertEquals(waiverPercentage, persistedWaiver.allowedPaymentPercentage());
        assertEquals(fixture.waiverApproverId, persistedWaiver.approvedById());

        PersistedWaiverAddDropState waivedState =
                persistedWaiverAddDropState(registrationId, fixture);
        assertMoneyEquals(
                minimumPaymentFor(waivedState.totalDue(), waiverPercentage),
                waivedState.minimumPayment());
        assertEquals(TuitionAccountStatus.PENDING, waivedState.accountStatus());

        PersistedAddDropPayment payment = new TransactionTemplate(transactionManager)
                .execute(status -> {
                    entityManager.clear();
                    TuitionAccount account = tuitionAccountRepository
                            .findByRegistrationId(registrationId).orElseThrow();
                    BigDecimal paymentAmount = account.getTotalDue()
                            .subtract(NORMAL_COST_PER_CREDIT
                                    .divide(BigDecimal.valueOf(2)));
                    Payment savedPayment = paymentRepository.save(Payment.builder()
                            .tuitionAccount(account)
                            .idempotencyKey("task57-waiver-add-drop-" + UUID.randomUUID())
                            .appliedToAccount(false)
                            .amount(paymentAmount)
                            .paymentMethod(PaymentMethod.BANK_TRANSFER)
                            .status(PaymentStatus.VERIFIED)
                            .initiatedAt(LocalDateTime.now())
                            .expiresAt(LocalDateTime.now().plusDays(1))
                            .build());
                    entityManager.flush();
                    return new PersistedAddDropPayment(
                            savedPayment.getId(),
                            account.getTuitionAmount(),
                            account.getTotalDue(),
                            paymentAmount);
                });
        assertNotNull(payment);
        assertTrue(payment.paymentAmount().compareTo(payment.originalTotalDue()) < 0);
        assertTrue(payment.paymentAmount().compareTo(BigDecimal.ZERO) > 0);
        assertTrue(tuitionAccountDomainService
                .updateTuitionAccountAndProcessRegistration(payment.paymentId()));

        PersistedWaiverAddDropState fundedState =
                persistedWaiverAddDropState(registrationId, fixture);
        assertMoneyEquals(payment.originalTuition(), fundedState.tuitionAmount());
        assertMoneyEquals(payment.originalTotalDue(), fundedState.totalDue());
        assertMoneyEquals(payment.paymentAmount(), fundedState.totalPaid());
        assertMoneyEquals(
                payment.originalTotalDue().subtract(payment.paymentAmount()),
                fundedState.balance());
        assertMoneyEquals(
                minimumPaymentFor(fundedState.totalDue(), waiverPercentage),
                fundedState.minimumPayment());
        assertEquals(TuitionAccountStatus.PARTIAL, fundedState.accountStatus());
        assertTrue(fundedState.credits().isEmpty());
        assertEquals(1, fundedState.payments().size());
        PersistedPaymentSnapshot verifiedPayment = fundedState.payments().get(0);
        assertEquals(payment.paymentId(), verifiedPayment.id());
        assertMoneyEquals(payment.paymentAmount(), verifiedPayment.amount());
        assertEquals(PaymentStatus.VERIFIED, verifiedPayment.status());
        assertEquals(Boolean.TRUE, verifiedPayment.appliedToAccount());
        assertMoneyEquals(
                payment.paymentAmount(),
                fundedState.payments().stream()
                        .map(PersistedPaymentSnapshot::amount)
                        .reduce(BigDecimal.ZERO, BigDecimal::add));

        BigDecimal unitCost = NORMAL_COST_PER_CREDIT;
        BigDecimal expectedTuitionAfterFirstDrop =
                payment.originalTuition().subtract(unitCost);
        BigDecimal expectedDueAfterFirstDrop =
                payment.originalTotalDue().subtract(unitCost);
        BigDecimal expectedCreditAfterFirstDrop =
                payment.paymentAmount().subtract(expectedDueAfterFirstDrop);
        registrationService.dropCourseDuringAddDrop(
                fixture.student, registrationId, firstAdditionalCourseId, null);

        PersistedWaiverAddDropState firstDropState =
                persistedWaiverAddDropState(registrationId, fixture);
        assertMoneyEquals(expectedTuitionAfterFirstDrop, firstDropState.tuitionAmount());
        assertMoneyEquals(expectedDueAfterFirstDrop, firstDropState.totalDue());
        assertMoneyEquals(payment.paymentAmount(), firstDropState.totalPaid());
        assertMoneyEquals(BigDecimal.ZERO, firstDropState.balance());
        assertMoneyEquals(
                minimumPaymentFor(firstDropState.totalDue(), waiverPercentage),
                firstDropState.minimumPayment());
        assertEquals(TuitionAccountStatus.PAID, firstDropState.accountStatus());
        assertEquals(1, firstDropState.credits().size());
        PersistedCreditSnapshot firstCredit = firstDropState.credits().get(0);
        assertEquals(fixture.semesterId, firstCredit.sourceSemesterId());
        assertMoneyEquals(expectedCreditAfterFirstDrop, firstCredit.amount());
        assertFalse(Boolean.TRUE.equals(firstCredit.applied()));
        assertEquals(fundedState.payments(), firstDropState.payments());
        assertMoneyEquals(
                payment.paymentAmount(),
                firstDropState.payments().stream()
                        .map(PersistedPaymentSnapshot::amount)
                        .reduce(BigDecimal.ZERO, BigDecimal::add));
        assertEquals(2, firstDropState.items().size());
        assertEquals(fixture.creditUnits + 1, firstDropState.totalCreditUnits());

        BigDecimal expectedTuitionAfterSecondDrop =
                payment.originalTuition().subtract(unitCost.multiply(BigDecimal.valueOf(2)));
        BigDecimal expectedDueAfterSecondDrop =
                payment.originalTotalDue().subtract(unitCost.multiply(BigDecimal.valueOf(2)));
        BigDecimal expectedCreditAfterSecondDrop =
                payment.paymentAmount().subtract(expectedDueAfterSecondDrop);
        registrationService.dropCourseDuringAddDrop(
                fixture.student, registrationId, secondAdditionalCourseId, null);

        PersistedWaiverAddDropState secondDropState =
                persistedWaiverAddDropState(registrationId, fixture);
        assertMoneyEquals(expectedTuitionAfterSecondDrop, secondDropState.tuitionAmount());
        assertMoneyEquals(expectedDueAfterSecondDrop, secondDropState.totalDue());
        assertMoneyEquals(payment.paymentAmount(), secondDropState.totalPaid());
        assertMoneyEquals(BigDecimal.ZERO, secondDropState.balance());
        assertMoneyEquals(
                minimumPaymentFor(secondDropState.totalDue(), waiverPercentage),
                secondDropState.minimumPayment());
        assertEquals(TuitionAccountStatus.PAID, secondDropState.accountStatus());
        assertEquals(1, secondDropState.credits().size());
        PersistedCreditSnapshot secondCredit = secondDropState.credits().get(0);
        assertEquals(firstCredit.id(), secondCredit.id());
        assertEquals(fixture.semesterId, secondCredit.sourceSemesterId());
        assertMoneyEquals(expectedCreditAfterSecondDrop, secondCredit.amount());
        assertFalse(Boolean.TRUE.equals(secondCredit.applied()));
        assertEquals(firstDropState.payments(), secondDropState.payments());
        assertEquals(fundedState.payments(), secondDropState.payments());
        assertMoneyEquals(
                payment.paymentAmount(),
                secondDropState.payments().stream()
                        .map(PersistedPaymentSnapshot::amount)
                        .reduce(BigDecimal.ZERO, BigDecimal::add));
        assertEquals(1, secondDropState.items().size());
        assertEquals(fixture.creditUnits, secondDropState.totalCreditUnits());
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
    void applyingMinimumPaymentWaitsForRegistrarClearanceBeforeCompletion() {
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
                            payment.getAmount(),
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

        PersistedPaymentResult persisted = paymentResult(paymentIds);

        assertNotNull(persisted);
        assertEquals(
                RegistrationStatus.PENDING_REGISTRAR,
                persisted.registrationStatus());
        assertEquals(paymentIds.accountId(), persisted.accountId());
        assertEquals(paymentIds.paymentAmount(), persisted.totalPaid());
        assertEquals(paymentIds.paymentAmount(), persisted.paymentAmount());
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

        RegistrationResponse cleared = registrationService.clearRegistration(
                fixture.registrar, registrationId);
        assertEquals(RegistrationStatus.COMPLETED, cleared.getStatus());
        ResponseStatusException duplicateClearance = assertThrows(
                ResponseStatusException.class,
                () -> registrationService.clearRegistration(
                        fixture.registrar, registrationId));
        assertEquals(HttpStatus.BAD_REQUEST, duplicateClearance.getStatusCode());
        assertEquals(
                RegistrationStatus.COMPLETED,
                persistedRegistration(registrationId).getStatus());
    }

    @Test
    void paymentBelowMinimumLeavesRegistrationIneligibleForRegistrarClearance() {
        fixture = createFixture(NORMAL_COST_PER_CREDIT);
        UUID registrationId = createAndSubmitRegistration(fixture);
        registrationService.approveRegistration(
                fixture.dean, registrationId, new DeanReviewRequest());

        PersistedPaymentIds paymentIds = new TransactionTemplate(transactionManager)
                .execute(status -> {
                    entityManager.clear();
                    TuitionAccount account = tuitionAccountRepository
                            .findByRegistrationId(registrationId).orElseThrow();
                    BigDecimal paymentAmount = account.getMinimumPayment()
                            .subtract(new BigDecimal("0.01"));
                    assertTrue(paymentAmount.compareTo(BigDecimal.ZERO) > 0);

                    Payment payment = paymentRepository.save(Payment.builder()
                            .tuitionAccount(account)
                            .idempotencyKey("task57-below-min-" + UUID.randomUUID())
                            .appliedToAccount(false)
                            .amount(paymentAmount)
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
                            account.getMinimumPayment(),
                            payment.getAmount(),
                            account.getTotalDue(),
                            account.getBalance());
                });
        assertNotNull(paymentIds);
        assertTrue(paymentIds.paymentAmount()
                .compareTo(paymentIds.minimumPayment()) < 0);

        assertTrue(tuitionAccountDomainService
                .updateTuitionAccountAndProcessRegistration(paymentIds.paymentId()));

        PersistedPaymentResult persisted = paymentResult(paymentIds);
        assertEquals(RegistrationStatus.APPROVED, persisted.registrationStatus());
        assertEquals(TuitionAccountStatus.PENDING, persisted.accountStatus());
        assertEquals(paymentIds.paymentAmount(), persisted.totalPaid());
        assertTrue(persisted.paymentApplied());
        assertEquals(
                paymentIds.initialBalance().subtract(paymentIds.paymentAmount()),
                persisted.balance());
        assertEquals(
                RegistrationStatus.APPROVED,
                persistedRegistration(registrationId).getStatus());

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> registrationService.clearRegistration(
                        fixture.registrar, registrationId));
        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatusCode());
    }

    @Test
    void clearanceRejectsInvalidStateAndUnmetThresholdWithoutPartialUpdate() {
        fixture = createFixture(NORMAL_COST_PER_CREDIT);
        UUID registrationId = createAndSubmitRegistration(fixture);
        registrationService.approveRegistration(
                fixture.dean, registrationId, new DeanReviewRequest());

        ResponseStatusException invalidState = assertThrows(
                ResponseStatusException.class,
                () -> registrationService.clearRegistration(
                        fixture.registrar, registrationId));
        assertEquals(HttpStatus.BAD_REQUEST, invalidState.getStatusCode());
        assertEquals(
                RegistrationStatus.APPROVED,
                persistedRegistration(registrationId).getStatus());

        setRegistrationStatus(registrationId, RegistrationStatus.PENDING_REGISTRAR);
        ResponseStatusException unmetThreshold = assertThrows(
                ResponseStatusException.class,
                () -> registrationService.clearRegistration(
                        fixture.registrar, registrationId));
        assertEquals(HttpStatus.BAD_REQUEST, unmetThreshold.getStatusCode());

        Registration persisted = persistedRegistration(registrationId);
        assertEquals(RegistrationStatus.PENDING_REGISTRAR, persisted.getStatus());
        assertEquals(
                TuitionAccountStatus.PENDING,
                tuitionAccountRepository.findByRegistrationId(registrationId)
                        .orElseThrow().getTuitionAccountStatus());
    }

    @Test
    void studentDeanBursarAndAccountantCannotClearRegistrations() {
        for (UserRole role : List.of(
                UserRole.STUDENT,
                UserRole.DEAN,
                UserRole.BURSAR,
                UserRole.ACCOUNTANT)) {
            ResponseStatusException exception = assertThrows(
                    ResponseStatusException.class,
                    () -> registrationService.clearRegistration(
                            actor(role), UUID.randomUUID()));
            assertEquals(HttpStatus.FORBIDDEN, exception.getStatusCode());
        }
    }

    @Test
    void failedTuitionAccountInsertRollsBackRegistrationApproval() {
        fixture = createFixture(MAX_FEE_STRUCTURE_COST);
        UUID registrationId = createAndSubmitRegistration(fixture);
        assertEquals(
                RegistrationStatus.PENDING_DEAN,
                persistedRegistration(registrationId).getStatus());

        DataIntegrityViolationException insertFailure = assertThrows(
                DataIntegrityViolationException.class,
                () -> registrationService.approveRegistration(
                        fixture.dean,
                        registrationId,
                        new DeanReviewRequest()));
        SQLException sqlException = null;
        for (Throwable cause = insertFailure;
                cause != null;
                cause = cause.getCause()) {
            if (cause instanceof SQLException sqlCause) {
                sqlException = sqlCause;
                break;
            }
        }
        assertNotNull(sqlException, "Expected a JDBC SQLException cause");
        assertEquals("22003", sqlException.getSQLState());

        Registration persisted = persistedRegistration(registrationId);
        assertEquals(RegistrationStatus.PENDING_DEAN, persisted.getStatus());
        assertTrue(tuitionAccountRepository
                .findByRegistrationId(registrationId).isEmpty());
        assertTrue(isPostgreSql());
    }

    private UUID createAndSubmitRegistration(Fixture currentFixture) {
        return createAndSubmitRegistration(
                currentFixture, currentFixture.courseId);
    }

    private UUID createAndSubmitRegistration(
            Fixture currentFixture, UUID... courseIds) {
        RegistrationResponse draft = registrationService.createDraft(
                currentFixture.student, new CreateRegistrationRequest());
        currentFixture.registrationIds.add(draft.getId());

        for (UUID courseId : courseIds) {
            AddCourseRequest addCourse = new AddCourseRequest();
            addCourse.setCourseId(courseId);
            registrationService.addCourse(
                    currentFixture.student, draft.getId(), addCourse);
        }

        RegistrationResponse submitted = registrationService.submitRegistration(
                currentFixture.student,
                draft.getId(),
                new SubmitRegistrationRequest());
        assertEquals(RegistrationStatus.PENDING_DEAN, submitted.getStatus());
        return draft.getId();
    }

    private UUID createRegistrationWithCarryoverCredits(
            Fixture currentFixture, List<BigDecimal> amounts) {
        CarryoverFixture carryoverFixture = createCarryoverFixture(
                currentFixture, amounts.get(0));
        currentFixture.carryoverSemesterId = carryoverFixture.semesterId();
        currentFixture.gradeImportLogId = carryoverFixture.gradeImportLogId();
        currentFixture.studentGradeId = carryoverFixture.studentGradeId();
        currentFixture.carryoverCreditBalanceId =
                carryoverFixture.creditBalanceId();

        for (int index = 1; index < amounts.size(); index++) {
            createAdditionalCarryoverCredit(
                    currentFixture,
                    carryoverFixture.semesterId(),
                    amounts.get(index));
        }

        RegistrationResponse draft = registrationService.createDraft(
                currentFixture.student, new CreateRegistrationRequest());
        currentFixture.registrationIds.add(draft.getId());
        RegistrationResponse submitted = registrationService.submitRegistration(
                currentFixture.student,
                draft.getId(),
                new SubmitRegistrationRequest());
        assertEquals(RegistrationStatus.PENDING_DEAN, submitted.getStatus());
        return draft.getId();
    }

    private void configureGrossCharges(
            Fixture currentFixture,
            UUID registrationId,
            BigDecimal grossCharges) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            entityManager.clear();
            Registration registration = registrationRepository
                    .findById(registrationId).orElseThrow();
            FeeStructure feeStructure = feeStructureRepository
                    .findById(currentFixture.feeStructureId).orElseThrow();
            _User dean = userRepository.findById(currentFixture.deanId)
                    .orElseThrow();
            BigDecimal tuitionAmount = feeStructure.getCostPerCreditUnit()
                    .multiply(BigDecimal.valueOf(
                            registration.getTotalCreditUnits()));
            BigDecimal adminCharges = grossCharges.subtract(tuitionAmount);
            assertTrue(adminCharges.compareTo(BigDecimal.ZERO) >= 0);

            if (adminCharges.compareTo(BigDecimal.ZERO) > 0) {
                Semester semester = semesterRepository
                        .findById(currentFixture.semesterId).orElseThrow();
                adminChargeRepository.save(AdminCharge.builder()
                        .semester(semester)
                        .name("T2 test administrative charge")
                        .amount(adminCharges)
                        .createdBy(dean)
                        .build());
            }
        });
    }

    private UUID createFollowingSemesterRegistration(
            Fixture currentFixture, BigDecimal grossCharges) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            entityManager.clear();
            Semester previousSemester = semesterRepository
                    .findById(currentFixture.semesterId).orElseThrow();
            previousSemester.setStatus(SemesterStatus.CLOSED);
            semesterRepository.save(previousSemester);

            String unique = UUID.randomUUID().toString();
            Semester nextSemester = semesterRepository.save(Semester.builder()
                    .academicYear("Task57-next-" + unique)
                    .semesterType(SemesterType.SECOND)
                    .status(SemesterStatus.ACTIVE)
                    .build());
            currentFixture.additionalSemesterIds.add(nextSemester.getId());

            _User student = userRepository.findById(currentFixture.studentId)
                    .orElseThrow();
            _User dean = userRepository.findById(currentFixture.deanId)
                    .orElseThrow();
            Program program = programRepository
                    .findById(currentFixture.programId).orElseThrow();
            Course course = courseRepository
                    .findById(currentFixture.courseId).orElseThrow();
            FeeStructure feeStructure = feeStructureRepository.save(
                    FeeStructure.builder()
                            .semester(nextSemester)
                            .program(program)
                            .costPerCreditUnit(BigDecimal.ONE)
                            .createdBy(dean)
                            .build());
            currentFixture.additionalFeeStructureIds.add(
                    feeStructure.getId());

            Registration registration = registrationRepository.save(
                    Registration.builder()
                            .student(student)
                            .semester(nextSemester)
                            .status(RegistrationStatus.PENDING_DEAN)
                            .totalCreditUnits(currentFixture.creditUnits)
                            .build());
            registrationItemRepository.save(RegistrationItem.builder()
                    .registration(registration)
                    .course(course)
                    .isCarryOver(false)
                    .isDroppable(true)
                    .build());
            BigDecimal tuitionAmount = BigDecimal.valueOf(
                    currentFixture.creditUnits);
            BigDecimal adminCharges = grossCharges.subtract(tuitionAmount);
            if (adminCharges.compareTo(BigDecimal.ZERO) < 0) {
                throw new IllegalArgumentException(
                        "gross charges must cover the fixture tuition");
            }
            if (adminCharges.compareTo(BigDecimal.ZERO) > 0) {
                adminChargeRepository.save(AdminCharge.builder()
                        .semester(nextSemester)
                        .name("T2 next-semester administrative charge")
                        .amount(adminCharges)
                        .createdBy(dean)
                        .build());
            }
            currentFixture.registrationIds.add(registration.getId());
            entityManager.flush();
            return registration.getId();
        });
    }

    private void setCreditCreatedAt(UUID creditBalanceId, LocalDateTime createdAt) {
        jdbcTemplate.update(
                "update credit_balances set created_at = ? where id = ?",
                Timestamp.valueOf(createdAt),
                creditBalanceId);
    }

    private UUID createCourse(Fixture currentFixture, int creditUnits) {
        String unique = UUID.randomUUID().toString();
        return new TransactionTemplate(transactionManager).execute(status -> {
            entityManager.clear();
            Department department = departmentRepository
                    .findById(currentFixture.departmentId).orElseThrow();
            Course course = courseRepository.save(Course.builder()
                    .courseCode("T57-DROP-" + unique)
                    .title("Lifecycle Add/Drop Course")
                    .courseType(CourseType.COMPULSORY)
                    .level(100)
                    .creditUnits(creditUnits)
                    .department(department)
                    .semesterType(SemesterType.FIRST)
                    .isDepartmentRestricted(false)
                    .isActive(true)
                    .build());
            entityManager.flush();
            return course.getId();
        });
    }

    private _User createBursar(Fixture currentFixture) {
        String unique = UUID.randomUUID().toString();
        _User bursar = new TransactionTemplate(transactionManager).execute(status ->
            userRepository.save(_User.builder()
                    .fullName("Task 57 Bursar " + unique)
                    .email("task57-bursar-" + unique + "@example.test")
                    .password("integration-test-password")
                    .userRole(UserRole.BURSAR)
                    .isActive(true)
                    .isBanned(false)
                .build()));
        currentFixture.waiverApproverId = bursar.getId();
        return bursar;
    }

    private CarryoverFixture createCarryoverFixture(
            Fixture currentFixture, BigDecimal creditAmount) {
        String unique = UUID.randomUUID().toString();
        return new TransactionTemplate(transactionManager).execute(status -> {
            entityManager.clear();
            _User student = userRepository.findById(currentFixture.studentId)
                    .orElseThrow();
            _User dean = userRepository.findById(currentFixture.deanId)
                    .orElseThrow();
            Course course = courseRepository.findById(currentFixture.courseId)
                    .orElseThrow();

            Semester priorSemester = semesterRepository.save(Semester.builder()
                    .academicYear("2024/2025-T57-" + unique)
                    .semesterType(SemesterType.FIRST)
                    .status(SemesterStatus.CLOSED)
                    .build());
            GradeImportLog importLog =
                    gradeImportLogRepository.save(GradeImportLog.builder()
                            .importedBy(dean)
                            .fileName("task57-carryover-" + unique + ".csv")
                            .totalRecords(1)
                            .successCount(1)
                            .errorCount(0)
                            .build());
            StudentGrade studentGrade =
                    studentGradeRepository.save(StudentGrade.builder()
                            .student(student)
                            .course(course)
                            .semester(priorSemester)
                            .grade("F")
                            .importBatch(importLog)
                            .build());
            CreditBalance creditBalance =
                    creditBalanceRepository.save(CreditBalance.builder()
                            .student(student)
                            .sourceSemester(priorSemester)
                            .amount(creditAmount)
                            .isApplied(false)
                            .build());
            entityManager.flush();

            return new CarryoverFixture(
                    priorSemester.getId(),
                    importLog.getId(),
                    studentGrade.getId(),
                    creditBalance.getId());
        });
    }

    private UUID createAdditionalCarryoverCredit(
            Fixture currentFixture, UUID sourceSemesterId, BigDecimal amount) {
        UUID creditBalanceId = new TransactionTemplate(transactionManager)
                .execute(status -> {
                    entityManager.clear();
                    _User student = userRepository
                            .findById(currentFixture.studentId)
                            .orElseThrow();
                    Semester sourceSemester = semesterRepository
                            .findById(sourceSemesterId)
                            .orElseThrow();
                    CreditBalance creditBalance = creditBalanceRepository.save(
                            CreditBalance.builder()
                                    .student(student)
                                    .sourceSemester(sourceSemester)
                                    .amount(amount)
                                    .isApplied(false)
                                    .build());
                    entityManager.flush();
                    return creditBalance.getId();
                });
        currentFixture.additionalCarryoverCreditBalanceIds.add(creditBalanceId);
        return creditBalanceId;
    }

    private void openAddDropWindow(UUID semesterId) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            entityManager.clear();
            Semester semester = semesterRepository.findById(semesterId).orElseThrow();
            semester.setAddDropStart(LocalDate.now().minusDays(1));
            semester.setAddDropEnd(LocalDate.now().plusDays(1));
            semesterRepository.save(semester);
        });
    }

    private Registration persistedRegistration(UUID registrationId) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            entityManager.clear();
            return registrationRepository.findById(registrationId).orElseThrow();
        });
    }

    private PersistedAddDropFinancialState persistedAddDropFinancialState(
            UUID registrationId, UUID studentId, UUID semesterId) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            entityManager.clear();
            TuitionAccount account = tuitionAccountRepository
                    .findByRegistrationId(registrationId).orElseThrow();
            List<PersistedPaymentSnapshot> payments = paymentRepository
                    .findByTuitionAccountId(account.getId())
                    .stream()
                    .map(value -> new PersistedPaymentSnapshot(
                            value.getId(),
                            value.getAmount(),
                            value.getStatus(),
                            value.getAppliedToAccount()))
                    .sorted(Comparator.comparing(PersistedPaymentSnapshot::id))
                    .toList();
            List<PersistedCreditSnapshot> credits = creditBalanceRepository
                    .findByStudentIdAndSourceSemesterId(studentId, semesterId)
                    .stream()
                    .map(value -> new PersistedCreditSnapshot(
                            value.getId(),
                            value.getSourceSemester().getId(),
                            value.getAmount(),
                            value.getIsApplied()))
                    .sorted(Comparator.comparing(PersistedCreditSnapshot::id))
                    .toList();
            return new PersistedAddDropFinancialState(
                    account.getTuitionAmount(),
                    account.getTotalDue(),
                    account.getTotalPaid(),
                    account.getBalance(),
                    payments,
                    credits);
        });
    }

    private PersistedWaiverAddDropState persistedWaiverAddDropState(
            UUID registrationId, Fixture currentFixture) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            entityManager.clear();
            Registration registration = registrationRepository
                    .findById(registrationId).orElseThrow();
            TuitionAccount account = tuitionAccountRepository
                    .findByRegistrationId(registrationId).orElseThrow();
            List<PersistedPaymentSnapshot> payments = paymentRepository
                    .findByTuitionAccountId(account.getId())
                    .stream()
                    .map(value -> new PersistedPaymentSnapshot(
                            value.getId(),
                            value.getAmount(),
                            value.getStatus(),
                            value.getAppliedToAccount()))
                    .sorted(Comparator.comparing(PersistedPaymentSnapshot::id))
                    .toList();
            List<PersistedCreditSnapshot> credits = creditBalanceRepository
                    .findByStudentIdAndSourceSemesterId(
                            currentFixture.studentId, currentFixture.semesterId)
                    .stream()
                    .map(value -> new PersistedCreditSnapshot(
                            value.getId(),
                            value.getSourceSemester().getId(),
                            value.getAmount(),
                            value.getIsApplied()))
                    .sorted(Comparator.comparing(PersistedCreditSnapshot::id))
                    .toList();
            List<PersistedRegistrationItem> items =
                    registrationItemRepository.findByRegistrationId(registrationId)
                            .stream()
                            .map(item -> new PersistedRegistrationItem(
                                    item.getCourse().getId(),
                                    item.getCourse().getCreditUnits(),
                                    item.getIsCarryOver(),
                                    item.getIsDroppable()))
                            .toList();

            return new PersistedWaiverAddDropState(
                    account.getId(),
                    account.getTuitionAmount(),
                    account.getTotalDue(),
                    account.getMinimumPayment(),
                    account.getTotalPaid(),
                    account.getBalance(),
                    account.getTuitionAccountStatus(),
                    registration.getTotalCreditUnits(),
                    items,
                    payments,
                    credits);
        });
    }

    private PersistedWaiverSnapshot persistedWaiverSnapshot(UUID accountId) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            entityManager.clear();
            Waiver waiver = waiverRepository.findByTuitionAccountId(accountId)
                    .orElseThrow();
            return new PersistedWaiverSnapshot(
                    waiver.getId(),
                    waiver.getAllowedPaymentPercentage(),
                    waiver.getApprovedBy().getId());
        });
    }

    private List<PersistedRegistrationItem> persistedRegistrationItems(
            UUID registrationId) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            entityManager.clear();
            return registrationItemRepository.findByRegistrationId(registrationId)
                    .stream()
                    .map(item -> new PersistedRegistrationItem(
                            item.getCourse().getId(),
                            item.getCourse().getCreditUnits(),
                            item.getIsCarryOver(),
                            item.getIsDroppable()))
                    .toList();
        });
    }

    private PersistedCarryoverApproval persistedCarryoverApproval(
            UUID registrationId, Fixture currentFixture) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            entityManager.clear();
            Registration registration = registrationRepository
                    .findById(registrationId).orElseThrow();
            TuitionAccount account = tuitionAccountRepository
                    .findByRegistrationId(registrationId).orElseThrow();
            List<PersistedRegistrationItem> items =
                    registrationItemRepository.findByRegistrationId(registrationId)
                            .stream()
                            .map(item -> new PersistedRegistrationItem(
                                    item.getCourse().getId(),
                                    item.getCourse().getCreditUnits(),
                                    item.getIsCarryOver(),
                                    item.getIsDroppable()))
                            .toList();
            List<PersistedCarryoverCredit> credits =
                    creditBalanceRepository.findByStudentIdAndSourceSemesterId(
                                    currentFixture.studentId,
                                    currentFixture.carryoverSemesterId)
                            .stream()
                            .map(credit -> new PersistedCarryoverCredit(
                                    credit.getId(),
                                    credit.getSourceSemester().getId(),
                                    credit.getAmount(),
                                    credit.getIsApplied(),
                                    credit.getAppliedAt()))
                            .toList();
            List<PersistedPaymentSnapshot> payments =
                    paymentRepository.findByTuitionAccountId(account.getId())
                            .stream()
                            .map(payment -> new PersistedPaymentSnapshot(
                                    payment.getId(),
                                    payment.getAmount(),
                                    payment.getStatus(),
                                    payment.getAppliedToAccount()))
                            .sorted(Comparator.comparing(
                                    PersistedPaymentSnapshot::id))
                            .toList();

            return new PersistedCarryoverApproval(
                    registration.getStatus(),
                    registration.getTotalCreditUnits(),
                    items,
                    account.getTuitionAmount(),
                    account.getCreditCarriedForward(),
                    account.getTotalDue(),
                    account.getMinimumPayment(),
                    account.getTotalPaid(),
                    credits,
                    payments);
        });
    }

    private PersistedReportFinancialState persistedReportFinancialState(
            UUID registrationId, Fixture currentFixture) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            entityManager.clear();
            TuitionAccount account = tuitionAccountRepository
                    .findByRegistrationId(registrationId).orElseThrow();
            List<PersistedCarryoverCredit> credits =
                    creditBalanceRepository.findByStudentIdAndSourceSemesterId(
                                    currentFixture.studentId,
                                    currentFixture.carryoverSemesterId)
                            .stream()
                            .map(credit -> new PersistedCarryoverCredit(
                                    credit.getId(),
                                    credit.getSourceSemester().getId(),
                                    credit.getAmount(),
                                    credit.getIsApplied(),
                                    credit.getAppliedAt()))
                            .toList();
            List<PersistedPaymentSnapshot> payments =
                    paymentRepository.findByTuitionAccountId(account.getId())
                            .stream()
                            .map(payment -> new PersistedPaymentSnapshot(
                                    payment.getId(),
                                    payment.getAmount(),
                                    payment.getStatus(),
                                    payment.getAppliedToAccount()))
                            .sorted(Comparator.comparing(
                                    PersistedPaymentSnapshot::id))
                            .toList();

            return new PersistedReportFinancialState(
                    account.getId(),
                    account.getTuitionAmount(),
                    account.getAdminChargesTotal(),
                    account.getWaiverAmount(),
                    account.getCreditCarriedForward(),
                    account.getTotalDue(),
                    account.getTotalPaid(),
                    account.getMinimumPayment(),
                    account.getBalance(),
                    account.getTuitionAccountStatus(),
                    credits,
                    payments);
        });
    }

    private List<PersistedCarryoverCredit> persistedCarryoverCredits(
            Fixture currentFixture) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            entityManager.clear();
            return creditBalanceRepository.findByStudentIdAndSourceSemesterId(
                            currentFixture.studentId,
                            currentFixture.carryoverSemesterId)
                    .stream()
                    .map(credit -> new PersistedCarryoverCredit(
                            credit.getId(),
                            credit.getSourceSemester().getId(),
                            credit.getAmount(),
                            credit.getIsApplied(),
                            credit.getAppliedAt()))
                    .toList();
        });
    }

    private UUID persistPendingBankTransfer(
            UUID accountId, BigDecimal paymentAmount) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            entityManager.clear();
            TuitionAccount account = tuitionAccountRepository
                    .findById(accountId).orElseThrow();
            Payment payment = paymentRepository.save(Payment.builder()
                    .tuitionAccount(account)
                    .idempotencyKey("task57-report-" + UUID.randomUUID())
                    .appliedToAccount(false)
                    .amount(paymentAmount)
                    .paymentMethod(PaymentMethod.BANK_TRANSFER)
                    .status(PaymentStatus.PENDING)
                    .tellerImageUrl("https://example.test/task57-teller.png")
                    .initiatedAt(LocalDateTime.now())
                    .expiresAt(LocalDateTime.now().plusDays(7))
                    .build());
            entityManager.flush();
            UUID paymentId = payment.getId();
            entityManager.clear();
            Payment persistedPayment = paymentRepository.findById(paymentId)
                    .orElseThrow();
            assertEquals(PaymentStatus.PENDING, persistedPayment.getStatus());
            assertFalse(Boolean.TRUE.equals(persistedPayment.getAppliedToAccount()));
            return paymentId;
        });
    }

    private void assertMandatoryCarryover(PersistedRegistrationItem item) {
        assertEquals(fixture.courseId, item.courseId());
        assertTrue(Boolean.TRUE.equals(item.isCarryOver()));
        assertFalse(Boolean.TRUE.equals(item.isDroppable()));
    }

    private void assertMoneyEquals(BigDecimal expected, BigDecimal actual) {
        assertNotNull(actual);
        assertEquals(0, expected.compareTo(actual));
    }

    private BigDecimal minimumPaymentFor(BigDecimal totalDue, int percentage) {
        return totalDue.multiply(BigDecimal.valueOf(percentage))
                .divide(BigDecimal.valueOf(100))
                .setScale(2, RoundingMode.CEILING);
    }

    private BigDecimal paymentTotal(PersistedAddDropFinancialState state) {
        return state.payments().stream()
                .map(PersistedPaymentSnapshot::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private PersistedPaymentResult paymentResult(PersistedPaymentIds paymentIds) {
        return new TransactionTemplate(transactionManager).execute(status -> {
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
    }

    private void setRegistrationStatus(
            UUID registrationId,
            RegistrationStatus status) {
        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            entityManager.clear();
            Registration registration = registrationRepository
                    .findById(registrationId).orElseThrow();
            registration.setStatus(status);
            registrationRepository.save(registration);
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
            _User registrar = userRepository.save(_User.builder()
                    .fullName("Task 57 Registrar " + unique)
                    .email("task57-registrar-" + unique + "@example.test")
                    .password("integration-test-password")
                    .userRole(UserRole.REGISTRAR)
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
                    registrar,
                    program.getId(),
                    department.getId(),
                    student.getId(),
                    dean.getId(),
                    registrar.getId(),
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

    private _User actor(UserRole role) {
        return _User.builder()
                .id(UUID.randomUUID())
                .email(role.name().toLowerCase() + "-" + UUID.randomUUID()
                        + "@example.test")
                .fullName(role.name())
                .userRole(role)
                .build();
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

    private record CarryoverFixture(
            UUID semesterId,
            UUID gradeImportLogId,
            UUID studentGradeId,
            UUID creditBalanceId) {
    }

    private record PersistedRegistrationItem(
            UUID courseId,
            int creditUnits,
            Boolean isCarryOver,
            Boolean isDroppable) {
    }

    private record PersistedCarryoverCredit(
            UUID id,
            UUID sourceSemesterId,
            BigDecimal amount,
            Boolean applied,
            LocalDateTime appliedAt) {
    }

    private record PersistedCarryoverApproval(
            RegistrationStatus registrationStatus,
            int totalCreditUnits,
            List<PersistedRegistrationItem> items,
            BigDecimal tuitionAmount,
            BigDecimal creditCarriedForward,
            BigDecimal totalDue,
            BigDecimal minimumPayment,
            BigDecimal totalPaid,
            List<PersistedCarryoverCredit> credits,
            List<PersistedPaymentSnapshot> payments) {
    }

    private record PersistedReportFinancialState(
            UUID accountId,
            BigDecimal tuitionAmount,
            BigDecimal adminChargesTotal,
            BigDecimal waiverAmount,
            BigDecimal creditCarriedForward,
            BigDecimal totalDue,
            BigDecimal totalPaid,
            BigDecimal minimumPayment,
            BigDecimal balance,
            TuitionAccountStatus accountStatus,
            List<PersistedCarryoverCredit> credits,
            List<PersistedPaymentSnapshot> payments) {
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
            BigDecimal paymentAmount,
            BigDecimal totalDue,
            BigDecimal initialBalance) {
    }

    private record PersistedAddDropPayment(
            UUID paymentId,
            BigDecimal originalTuition,
            BigDecimal originalTotalDue,
            BigDecimal paymentAmount) {
    }

    private record PersistedPaymentSnapshot(
            UUID id,
            BigDecimal amount,
            PaymentStatus status,
            Boolean appliedToAccount) {
    }

    private record PersistedCreditSnapshot(
            UUID id,
            UUID sourceSemesterId,
            BigDecimal amount,
            Boolean applied) {
    }

    private record PersistedAddDropFinancialState(
            BigDecimal tuitionAmount,
            BigDecimal totalDue,
            BigDecimal totalPaid,
            BigDecimal balance,
            List<PersistedPaymentSnapshot> payments,
            List<PersistedCreditSnapshot> credits) {
    }

    private record PersistedWaiverAddDropState(
            UUID accountId,
            BigDecimal tuitionAmount,
            BigDecimal totalDue,
            BigDecimal minimumPayment,
            BigDecimal totalPaid,
            BigDecimal balance,
            TuitionAccountStatus accountStatus,
            int totalCreditUnits,
            List<PersistedRegistrationItem> items,
            List<PersistedPaymentSnapshot> payments,
            List<PersistedCreditSnapshot> credits) {
    }

    private record PersistedWaiverSnapshot(
            UUID id,
            int allowedPaymentPercentage,
            UUID approvedById) {
    }

    private static final class Fixture {

        private final _User student;
        private final _User dean;
        private final _User registrar;
        private final UUID programId;
        private final UUID departmentId;
        private final UUID studentId;
        private final UUID deanId;
        private final UUID registrarId;
        private final UUID semesterId;
        private final UUID courseId;
        private UUID additionalCourseId;
        private final List<UUID> additionalCourseIds = new ArrayList<>();
        private final UUID feeStructureId;
        private final int creditUnits;
        private final int minimumPaymentPercentage;
        private final List<UUID> registrationIds = new ArrayList<>();
        private final List<UUID> additionalSemesterIds = new ArrayList<>();
        private final List<UUID> additionalFeeStructureIds = new ArrayList<>();
        private final List<UUID> additionalCarryoverCreditBalanceIds =
                new ArrayList<>();
        private UUID carryoverSemesterId;
        private UUID gradeImportLogId;
        private UUID studentGradeId;
        private UUID carryoverCreditBalanceId;
        private UUID waiverApproverId;

        private Fixture(
                _User student,
                _User dean,
                _User registrar,
                UUID programId,
                UUID departmentId,
                UUID studentId,
                UUID deanId,
                UUID registrarId,
                UUID semesterId,
                UUID courseId,
                UUID feeStructureId,
                int creditUnits,
                int minimumPaymentPercentage) {
            this.student = student;
            this.dean = dean;
            this.registrar = registrar;
            this.programId = programId;
            this.departmentId = departmentId;
            this.studentId = studentId;
            this.deanId = deanId;
            this.registrarId = registrarId;
            this.semesterId = semesterId;
            this.courseId = courseId;
            this.feeStructureId = feeStructureId;
            this.creditUnits = creditUnits;
            this.minimumPaymentPercentage = minimumPaymentPercentage;
        }
    }
}
