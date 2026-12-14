package com.kad.jet.report.service;

import com.kad.jet.finance.model.TuitionAccount;
import com.kad.jet.finance.model.TuitionAccountStatus;
import com.kad.jet.finance.repository.TuitionAccountRepository;
import com.kad.jet.finance.repository.WaiverRepository;
import com.kad.jet.registration.model.Registration;
import com.kad.jet.registration.model.RegistrationStatus;
import com.kad.jet.registration.repository.RegistrationItemRepository;
import com.kad.jet.registration.repository.RegistrationRepository;
import com.kad.jet.report.dto.PaymentSummaryReport;
import com.kad.jet.semester.model.Semester;
import com.kad.jet.semester.model.SemesterType;
import com.kad.jet.semester.repository.SemesterRepository;
import com.kad.jet.student.repository.StudentProfileRepository;
import com.kad.jet.user.model.UserRole;
import com.kad.jet.user.model._User;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ReportServiceImpTest {

    @Mock private TuitionAccountRepository tuitionAccountRepository;
    @Mock private RegistrationRepository registrationRepository;
    @Mock private RegistrationItemRepository registrationItemRepository;
    @Mock private WaiverRepository waiverRepository;
    @Mock private SemesterRepository semesterRepository;
    @Mock private StudentProfileRepository studentProfileRepository;

    @InjectMocks private ReportServiceImp service;

    @Test
    void emptySemesterReturnsZeroTotalsAndCounts() {
        UUID semesterId = UUID.randomUUID();
        when(semesterRepository.findById(semesterId))
                .thenReturn(Optional.of(semester()));
        when(tuitionAccountRepository.findBySemesterId(semesterId))
                .thenReturn(List.of());

        PaymentSummaryReport report = service.getPaymentSummary(
                user(UserRole.BURSAR), semesterId);

        assertEquals(BigDecimal.ZERO, report.getTotalExpected());
        assertEquals(BigDecimal.ZERO, report.getTotalCollected());
        assertEquals(BigDecimal.ZERO, report.getTotalOutstanding());
        assertEquals(BigDecimal.ZERO, report.getTotalWaivers());
        assertEquals(0, report.getTotalStudents());
        assertEquals(0, report.getFullyPaidCount());
        assertEquals(0, report.getPartiallyPaidCount());
        assertEquals(0, report.getUnpaidCount());
        assertEquals(0, report.getAdjustedCount());
        assertEquals(0, report.getCompletedCount());
        assertEquals(List.of(), report.getStudentBreakdown());
    }

    @Test
    void mixedAccountsUseTheirOwnBalancesAndCountStatusesSeparately() {
        UUID semesterId = UUID.randomUUID();
        when(semesterRepository.findById(semesterId))
                .thenReturn(Optional.of(semester()));
        when(tuitionAccountRepository.findBySemesterId(semesterId))
                .thenReturn(List.of(
                        account(TuitionAccountStatus.PAID, "100.00", "120.00", "0.00", "1.00"),
                        account(TuitionAccountStatus.PARTIAL, "100.00", "75.00", "25.00", "1.00"),
                        account(TuitionAccountStatus.PENDING, "100.00", "0.00", "100.00", "1.00"),
                        account(TuitionAccountStatus.ADJUSTED, "100.00", "20.00", "80.00", "1.00"),
                        account(TuitionAccountStatus.COMPLETED, "100.00", "50.00", "50.00", "1.00")));
        when(studentProfileRepository.findById(any(UUID.class)))
                .thenReturn(Optional.empty());

        PaymentSummaryReport report = service.getPaymentSummary(
                user(UserRole.ACCOUNTANT), semesterId);

        assertEquals(new BigDecimal("500.00"), report.getTotalExpected());
        assertEquals(new BigDecimal("265.00"), report.getTotalCollected());
        assertEquals(new BigDecimal("255.00"), report.getTotalOutstanding());
        assertEquals(new BigDecimal("5.00"), report.getTotalWaivers());
        assertEquals(5, report.getTotalStudents());
        assertEquals(1, report.getFullyPaidCount());
        assertEquals(1, report.getPartiallyPaidCount());
        assertEquals(1, report.getUnpaidCount());
        assertEquals(1, report.getAdjustedCount());
        assertEquals(1, report.getCompletedCount());
        assertEquals(5, report.getStudentBreakdown().size());
        assertEquals(
                report.getTotalOutstanding(),
                report.getStudentBreakdown().stream()
                        .map(summary -> summary.getBalance())
                        .reduce(BigDecimal.ZERO, BigDecimal::add));

        verify(tuitionAccountRepository).findBySemesterId(semesterId);
    }

    @Test
    void overpaymentDoesNotCreateNegativeOutstandingBalance() {
        UUID semesterId = UUID.randomUUID();
        when(semesterRepository.findById(semesterId))
                .thenReturn(Optional.of(semester()));
        when(tuitionAccountRepository.findBySemesterId(semesterId))
                .thenReturn(List.of(account(
                        TuitionAccountStatus.PAID,
                        "100000.00",
                        "120000.00",
                        "0.00",
                        "0.00")));
        when(studentProfileRepository.findById(any(UUID.class)))
                .thenReturn(Optional.empty());

        PaymentSummaryReport report = service.getPaymentSummary(
                user(UserRole.BURSAR), semesterId);

        assertEquals(new BigDecimal("100000.00"), report.getTotalExpected());
        assertEquals(new BigDecimal("120000.00"), report.getTotalCollected());
        assertEquals(new BigDecimal("0.00"), report.getTotalOutstanding());
    }

    @Test
    void studentIsStillForbiddenFromPaymentSummary() {
        assertEquals(
                HttpStatus.FORBIDDEN,
                assertThrows(
                        ResponseStatusException.class,
                        () -> service.getPaymentSummary(
                                user(UserRole.STUDENT), UUID.randomUUID()))
                        .getStatusCode());

        verifyNoInteractions(
                tuitionAccountRepository,
                registrationRepository,
                registrationItemRepository,
                waiverRepository,
                semesterRepository,
                studentProfileRepository);
    }

    @Test
    void registrationSummaryCountsPendingRegistrarClearanceSeparately() {
        UUID semesterId = UUID.randomUUID();
        _User student = user(UserRole.STUDENT);
        when(semesterRepository.findById(semesterId))
                .thenReturn(Optional.of(semester()));
        when(registrationRepository.findBySemesterId(semesterId))
                .thenReturn(List.of(Registration.builder()
                        .id(UUID.randomUUID())
                        .student(student)
                        .semester(semester())
                        .status(RegistrationStatus.PENDING_REGISTRAR)
                        .totalCreditUnits(12)
                        .build()));
        when(studentProfileRepository.findById(student.getId()))
                .thenReturn(Optional.empty());

        var report = service.getRegistrationSummary(
                user(UserRole.REGISTRAR), semesterId);

        assertEquals(1, report.getTotalRegistrations());
        assertEquals(1, report.getPendingRegistrarCount());
        assertEquals(0, report.getPendingDeanCount());
        assertEquals(0, report.getCompletedCount());
        assertEquals(
                RegistrationStatus.PENDING_REGISTRAR,
                report.getEntries().get(0).getStatus());
    }

    private Semester semester() {
        return Semester.builder()
                .academicYear("2025/2026")
                .semesterType(SemesterType.FIRST)
                .build();
    }

    private TuitionAccount account(
            TuitionAccountStatus status,
            String totalDue,
            String totalPaid,
            String balance,
            String waiverAmount) {
        _User student = user(UserRole.STUDENT);
        return TuitionAccount.builder()
                .student(student)
                .tuitionAccountStatus(status)
                .totalDue(new BigDecimal(totalDue))
                .totalPaid(new BigDecimal(totalPaid))
                .balance(new BigDecimal(balance))
                .waiverAmount(new BigDecimal(waiverAmount))
                .build();
    }

    private _User user(UserRole role) {
        return _User.builder()
                .id(UUID.randomUUID())
                .fullName("Report Test Student")
                .userRole(role)
                .build();
    }
}
