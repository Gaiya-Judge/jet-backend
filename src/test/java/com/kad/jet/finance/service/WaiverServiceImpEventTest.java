package com.kad.jet.finance.service;

import com.kad.jet.config.SystemConfigKeys;
import com.kad.jet.config.service.SystemConfigService;
import com.kad.jet.finance.dto.CreateWaiverRequest;
import com.kad.jet.finance.dto.WaiverResponse;
import com.kad.jet.finance.model.TuitionAccount;
import com.kad.jet.finance.model.TuitionAccountStatus;
import com.kad.jet.finance.model.Waiver;
import com.kad.jet.finance.repository.TuitionAccountRepository;
import com.kad.jet.finance.repository.WaiverRepository;
import com.kad.jet.notification.event.WaiverAppliedEvent;
import com.kad.jet.student.model.StudentProfile;
import com.kad.jet.student.repository.StudentProfileRepository;
import com.kad.jet.user.model.UserRole;
import com.kad.jet.user.model._User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WaiverServiceImpEventTest {

    @Mock WaiverRepository waiverRepository;
    @Mock TuitionAccountRepository tuitionAccountRepository;
    @Mock StudentProfileRepository studentProfileRepository;
    @Mock SystemConfigService systemConfigService;
    @Mock ApplicationEventPublisher eventPublisher;

    private WaiverServiceImp service;
    private _User bursar;
    private _User student;
    private TuitionAccount account;

    @BeforeEach
    void setUp() {
        service = new WaiverServiceImp(
                waiverRepository,
                tuitionAccountRepository,
                studentProfileRepository,
                systemConfigService,
                eventPublisher);

        bursar = _User.builder()
                .id(UUID.randomUUID())
                .fullName("Bursar")
                .userRole(UserRole.BURSAR)
                .build();
        student = _User.builder()
                .id(UUID.randomUUID())
                .fullName("Student")
                .userRole(UserRole.STUDENT)
                .build();
        account = TuitionAccount.builder()
                .id(UUID.randomUUID())
                .student(student)
                .totalDue(new BigDecimal("1000.00"))
                .minimumPayment(new BigDecimal("700.00"))
                .balance(new BigDecimal("1000.00"))
                .tuitionAccountStatus(TuitionAccountStatus.PENDING)
                .build();
    }

    @Test
    void successfulApplicationPublishesEventOnceAfterSavingWaiverAndAccount() {
        UUID waiverId = UUID.randomUUID();
        when(tuitionAccountRepository.findById(account.getId()))
                .thenReturn(Optional.of(account));
        when(waiverRepository.existsByTuitionAccountId(account.getId()))
                .thenReturn(false);
        when(systemConfigService.getIntValue(
                SystemConfigKeys.MIN_PAYMENT_PERCENTAGE)).thenReturn(70);
        when(waiverRepository.save(any(Waiver.class))).thenAnswer(invocation -> {
            Waiver waiver = invocation.getArgument(0);
            waiver.setId(waiverId);
            return waiver;
        });
        when(studentProfileRepository.findById(student.getId()))
                .thenReturn(Optional.of(StudentProfile.builder()
                        .matricNumber("JET-001")
                        .build()));

        WaiverResponse response = service.applyWaiver(bursar, request(40));

        assertEquals(new BigDecimal("400.00"), account.getMinimumPayment());
        assertEquals(new BigDecimal("1000.00"), account.getTotalDue());
        assertEquals(new BigDecimal("1000.00"), account.getBalance());
        assertEquals(new BigDecimal("400.00"), response.getReducedMinimumPayment());
        assertEquals(new BigDecimal("700.00"), response.getOriginalMinimumPayment());

        ArgumentCaptor<WaiverAppliedEvent> eventCaptor =
                ArgumentCaptor.forClass(WaiverAppliedEvent.class);
        var callOrder = inOrder(
                waiverRepository,
                tuitionAccountRepository,
                eventPublisher);
        callOrder.verify(waiverRepository).save(any(Waiver.class));
        callOrder.verify(tuitionAccountRepository).save(account);
        callOrder.verify(eventPublisher).publishEvent(eventCaptor.capture());
        WaiverAppliedEvent event = eventCaptor.getValue();
        assertEquals(waiverId, event.waiverId());
        assertEquals(account.getId(), event.tuitionAccountId());
        assertEquals(student.getId(), event.studentId());
        assertEquals(bursar.getId(), event.bursarActorId());
    }

    @Test
    void rejectedApplicationDoesNotPublishEventOrPersistWaiver() {
        when(tuitionAccountRepository.findById(account.getId()))
                .thenReturn(Optional.of(account));
        when(waiverRepository.existsByTuitionAccountId(account.getId()))
                .thenReturn(false);
        when(systemConfigService.getIntValue(
                SystemConfigKeys.MIN_PAYMENT_PERCENTAGE)).thenReturn(70);

        assertThrows(ResponseStatusException.class,
                () -> service.applyWaiver(bursar, request(70)));

        verify(eventPublisher, never()).publishEvent(any());
        verify(waiverRepository, never()).save(any());
        verify(tuitionAccountRepository, never()).save(any());
    }

    @Test
    void retrievingExistingWaiverDoesNotPublishEvent() {
        UUID waiverId = UUID.randomUUID();
        Waiver waiver = Waiver.builder()
                .id(waiverId)
                .tuitionAccount(account)
                .allowedPaymentPercentage(40)
                .reducedMinimumPayment(new BigDecimal("400.00"))
                .reason("Approved support")
                .approvedBy(bursar)
                .build();
        when(tuitionAccountRepository.findById(account.getId()))
                .thenReturn(Optional.of(account));
        when(waiverRepository.findByTuitionAccountId(account.getId()))
                .thenReturn(Optional.of(waiver));
        when(systemConfigService.getIntValue(
                SystemConfigKeys.MIN_PAYMENT_PERCENTAGE)).thenReturn(70);
        when(studentProfileRepository.findById(student.getId()))
                .thenReturn(Optional.of(StudentProfile.builder()
                        .matricNumber("JET-001")
                        .build()));

        WaiverResponse response =
                service.getWaiverByTuitionAccount(bursar, account.getId());

        assertEquals(waiverId, response.getId());
        assertEquals(new BigDecimal("400.00"), response.getReducedMinimumPayment());
        assertEquals(new BigDecimal("700.00"), response.getOriginalMinimumPayment());
        verify(eventPublisher, never()).publishEvent(any());
    }

    private CreateWaiverRequest request(int percentage) {
        CreateWaiverRequest request = new CreateWaiverRequest();
        request.setTuitionAccountId(account.getId());
        request.setAllowedPaymentPercentage(percentage);
        request.setReason("Approved support");
        return request;
    }
}
