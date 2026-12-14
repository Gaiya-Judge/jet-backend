package com.kad.jet.registration.service;

import com.kad.jet.audit.service.RegistrationAssistanceAuditService;
import com.kad.jet.config.SystemConfigKeys;
import com.kad.jet.config.service.SystemConfigService;
import com.kad.jet.exception.CarryoverCreditLimitException;
import com.kad.jet.course.model.Course;
import com.kad.jet.course.repository.CourseRepository;
import com.kad.jet.finance.model.*;
import com.kad.jet.finance.repository.AdminChargeRepository;
import com.kad.jet.finance.repository.FeeStructureRepository;
import com.kad.jet.finance.repository.WaiverRepository;
import com.kad.jet.notification.event.AddDropCourseEvent;
import com.kad.jet.notification.event.RegistrationApprovedEvent;
import com.kad.jet.notification.event.RegistrationRejectedEvent;
import com.kad.jet.notification.event.RegistrationSubmittedEvent;
import com.kad.jet.student.repository.StudentGradeRepository;
import com.kad.jet.finance.repository.TuitionAccountRepository;
import com.kad.jet.registration.dto.*;
import com.kad.jet.registration.mapper.RegistrationMapper;
import com.kad.jet.registration.model.Registration;
import com.kad.jet.registration.model.RegistrationItem;
import com.kad.jet.registration.model.RegistrationStatus;
import com.kad.jet.finance.repository.CreditBalanceRepository;
import com.kad.jet.registration.repository.RegistrationItemRepository;
import com.kad.jet.registration.repository.RegistrationRepository;
import com.kad.jet.finance.service.TuitionAccountDomainService;
import com.kad.jet.semester.model.Semester;
import com.kad.jet.semester.model.SemesterStatus;
import com.kad.jet.semester.model.SemesterType;
import com.kad.jet.semester.repository.SemesterRepository;
import com.kad.jet.student.model.StudentGrade;
import com.kad.jet.student.model.StudentProfile;
import com.kad.jet.student.repository.StudentProfileRepository;
import com.kad.jet.user.model.UserRole;
import com.kad.jet.user.model._User;
import com.kad.jet.user.repository.UserRepository;
import com.kad.jet.user.utility.RoleChecker;
import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class RegistrationServiceImp implements RegistrationService{

    private static final Set<String> FAILING_GRADES = Set.of("D", "E", "F");

    private final RegistrationRepository registrationRepository;
    private final RegistrationItemRepository registrationItemRepository;
    private final CourseRepository courseRepository;
    private final SemesterRepository semesterRepository;
    private final StudentGradeRepository studentGradeRepository;
    private final StudentProfileRepository studentProfileRepository;
    private final TuitionAccountRepository tuitionRepository;
    private final FeeStructureRepository feeStructureRepository;
    private final AdminChargeRepository adminChargeRepository;
    private final WaiverRepository waiverRepository;
    private final CreditBalanceRepository creditBalanceRepository;
    private final TuitionAccountDomainService tuitionAccountDomainService;
    private final UserRepository userRepository;
    private final SystemConfigService systemConfigService;
    private final ApplicationEventPublisher eventPublisher;
    private final RegistrationAssistanceAuditService registrationAssistanceAuditService;

    @Override
    @Transactional
    public RegistrationResponse createDraft(_User currentUser, CreateRegistrationRequest request) {

        if (request == null) {
            request = new CreateRegistrationRequest();
        }

        if (!RoleChecker.hasAnyRole(currentUser, UserRole.STUDENT,
                UserRole.IT_ADMIN, UserRole.SUPER_ADMIN)) {
            throw new ResponseStatusException(
                    currentUser == null ? HttpStatus.UNAUTHORIZED : HttpStatus.FORBIDDEN, "unauthorized request");
        }

        boolean isAdmin = RoleChecker.hasAnyRole(currentUser,
                UserRole.IT_ADMIN, UserRole.SUPER_ADMIN);

        requireAssistReasonIfAdmin(isAdmin, request.getAssistReason());

        _User student = resolveStudent(request, currentUser, isAdmin);

        Semester activeSemester = semesterRepository
                .findByStatus(SemesterStatus.ACTIVE)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "no active semester. registration is closed"));

        if (registrationRepository.existsByStudentIdAndSemesterId(
                student.getId(), activeSemester.getId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "student already has a registration " +
                            "for this semester");
        }

        checkOutstandingBalance(student.getId());

        Registration registration = Registration.builder()
                .student(student)
                .semester(activeSemester)
                .status(RegistrationStatus.DRAFT)
                .totalCreditUnits(0)
                .assistedBy(isAdmin ? currentUser : null)
                .assistReason(isAdmin
                        ? request.getAssistReason() : null)
                .build();

        registration = registrationRepository.save(registration);

        autoAddCarryoverCourses(registration, student);

        registration = findById(registration.getId());

        if (isAdmin) {
            registrationAssistanceAuditService.recordAssistedAction(
                    currentUser, registration, "REGISTRATION_DRAFT_CREATED",
                    request.getAssistReason(), List.of());
        }

        return buildResponse(registration);
    }

    @Override
    public RegistrationResponse getRegistrationById(_User currentUser, UUID id) {

        if (!RoleChecker.hasAnyRole(currentUser,
                UserRole.STUDENT, UserRole.DEAN,
                UserRole.REGISTRAR, UserRole.IT_ADMIN,
                UserRole.SUPER_ADMIN, UserRole.BURSAR)) {
            throw new ResponseStatusException(
                    currentUser == null ? HttpStatus.UNAUTHORIZED : HttpStatus.FORBIDDEN, "unauthorized request");
        }

        Registration registration = findById(id);

        ensureStudentOwnsRegistration(currentUser, registration);

        return buildResponse(registration);
    }

    @Override
    public Page<RegistrationResponse> getAllRegistrations(_User currentUser, Pageable pageable) {

        if (!RoleChecker.hasAnyRole(currentUser,
                UserRole.DEAN, UserRole.REGISTRAR,
                UserRole.IT_ADMIN, UserRole.SUPER_ADMIN, UserRole.BURSAR)) {
            throw new ResponseStatusException(
                    currentUser == null ? HttpStatus.UNAUTHORIZED : HttpStatus.FORBIDDEN, "unauthorized request");
        }

        Page<Registration> registrations = registrationRepository.findAll(pageable);
        Map<UUID, UUID> tuitionIds = tuitionAccountIds(registrations.getContent());
        return registrations.map(registration -> buildResponse(registration, tuitionIds));
    }

    @Override
    public Page<RegistrationResponse> getPendingRegistrations(_User currentUser, Pageable pageable) {

        if (!RoleChecker.is_dean(currentUser)) {
            throw new ResponseStatusException(
                    currentUser == null ? HttpStatus.UNAUTHORIZED : HttpStatus.FORBIDDEN, "unauthorized request");
        }

        Page<Registration> registrations = registrationRepository
                .findByStatus(RegistrationStatus.PENDING_DEAN, pageable);
        Map<UUID, UUID> tuitionIds = tuitionAccountIds(registrations.getContent());
        return registrations.map(registration -> buildResponse(registration, tuitionIds));
    }

    @Override
    public List<RegistrationResponse> getMyRegistrations(_User currentUser) {

        if (!RoleChecker.is_student(currentUser)) {
            throw new ResponseStatusException(
                    currentUser == null ? HttpStatus.UNAUTHORIZED : HttpStatus.FORBIDDEN, "unauthorized request");
        }

        List<Registration> registrations = registrationRepository.findByStudentId(currentUser.getId());
        Map<UUID, UUID> tuitionIds = tuitionAccountIds(registrations);
        return registrations.stream().map(registration -> buildResponse(registration, tuitionIds)).toList();
    }

    @Override
    @Transactional
    public RegistrationResponse addCourse(_User currentUser, UUID registrationId, AddCourseRequest request) {

        if (request == null){
            request =  new AddCourseRequest();
        }

        if (!RoleChecker.hasAnyRole(currentUser, UserRole.STUDENT, UserRole.IT_ADMIN, UserRole.SUPER_ADMIN)) {
            throw new ResponseStatusException(
                    currentUser == null ? HttpStatus.UNAUTHORIZED : HttpStatus.FORBIDDEN, "unauthorized request");
        }

        boolean isAdmin = RoleChecker.hasAnyRole(currentUser,
                UserRole.IT_ADMIN, UserRole.SUPER_ADMIN);

        requireAssistReasonIfAdmin(isAdmin, request.getAssistReason());

        Registration registration = findById(registrationId);

        ensureStudentOwnsRegistration(currentUser, registration);

        if (registration.getStatus() != RegistrationStatus.DRAFT) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "only DRAFT registrations can be modified. " +
                            "current status: " + registration.getStatus());
        }

        Course course = courseRepository
                .findById(request.getCourseId())
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "course not found"));

        StudentProfile studentProfile = studentProfileRepository
                .findById(registration.getStudent().getId())
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "student profile not found"));

        boolean carryover = isCarryoverEligible(registration.getStudent(), course,
                registration.getSemester());

        // Ensure currently outstanding compulsory carryovers are present
        // before validating an ordinary course addition.
        if (!carryover) {
            autoAddCarryoverCourses(registration, registration.getStudent());
        }

        // Run all course validations
        validateCourseForRegistration(course, studentProfile, registration,
                registrationId, carryover);

        // Add the course
        RegistrationItem item = RegistrationItem.builder()
                .registration(registration)
                .course(course)
                .isCarryOver(carryover)
                .isDroppable(!carryover)
                .build();

        registrationItemRepository.save(item);

        registration.setTotalCreditUnits(
                registration.getTotalCreditUnits()
                        + course.getCreditUnits());

        Registration savedRegistration = registrationRepository.save(registration);
        if (isAdmin) {
            registrationAssistanceAuditService.recordAssistedAction(
                    currentUser, savedRegistration, "REGISTRATION_COURSE_ADDED",
                    request.getAssistReason(), List.of(course.getId()));
        }
        return buildResponse(savedRegistration);
    }


    @Override
    @Transactional
    public RegistrationResponse removeCourse(
            _User currentUser, UUID registrationId, UUID courseId, String assistReason) {

        if (!RoleChecker.hasAnyRole(currentUser,
                UserRole.STUDENT, UserRole.IT_ADMIN,
                UserRole.SUPER_ADMIN)) {
            throw new ResponseStatusException(
                    currentUser == null ? HttpStatus.UNAUTHORIZED : HttpStatus.FORBIDDEN, "unauthorized request");
        }

        boolean isAdmin = RoleChecker.hasAnyRole(currentUser,
                UserRole.IT_ADMIN, UserRole.SUPER_ADMIN);
        requireAssistReasonIfAdmin(isAdmin, assistReason);

        Registration registration = findById(registrationId);

        ensureStudentOwnsRegistration(currentUser, registration);

        if (registration.getStatus() != RegistrationStatus.DRAFT) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "only DRAFT registrations can be modified");
        }

        RegistrationItem item = registrationItemRepository
                .findByRegistrationIdAndCourseId(
                        registrationId, courseId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "course not found in this registration"));

        // Carryover courses cannot be removed
        if (!item.getIsDroppable()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "carryover courses cannot be removed " +
                            "from registration");
        }

        // Subtract credit units before deleting
        registration.setTotalCreditUnits(
                registration.getTotalCreditUnits()
                        - item.getCourse().getCreditUnits());

        registrationItemRepository.delete(item);

        Registration savedRegistration = registrationRepository.save(registration);
        if (isAdmin) {
            registrationAssistanceAuditService.recordAssistedAction(
                    currentUser, savedRegistration, "REGISTRATION_COURSE_REMOVED",
                    assistReason, List.of(courseId));
        }
        return buildResponse(savedRegistration);
    }

    // ... existing code ...
    @Override
    public List<RegistrationItemResponse> getRegistrationCourses(_User currentUser, UUID registrationId) {
        if (!RoleChecker.hasAnyRole(currentUser,
                UserRole.STUDENT, UserRole.DEAN,
                UserRole.REGISTRAR, UserRole.IT_ADMIN,
                UserRole.SUPER_ADMIN)) {
            throw new ResponseStatusException(
                    currentUser == null ? HttpStatus.UNAUTHORIZED : HttpStatus.FORBIDDEN, "unauthorized request");
        }

        Registration registration = findById(registrationId);

       ensureStudentOwnsRegistration(currentUser, registration);

        return registrationItemRepository
                .findByRegistrationId(registrationId)
                .stream()
                .map(RegistrationMapper::toItemDto)
                .toList();
    }

    @Override
    @Transactional
    public RegistrationResponse submitRegistration(_User currentUser, UUID registrationId, SubmitRegistrationRequest request) {

        if (request == null){
            request = new SubmitRegistrationRequest();
        }

        if (!RoleChecker.hasAnyRole(currentUser,
                UserRole.STUDENT, UserRole.IT_ADMIN,
                UserRole.SUPER_ADMIN)) {
            throw new ResponseStatusException(
                    currentUser == null ? HttpStatus.UNAUTHORIZED : HttpStatus.FORBIDDEN, "unauthorized request");
        }

        boolean isAdmin = RoleChecker.hasAnyRole(currentUser,
                UserRole.IT_ADMIN, UserRole.SUPER_ADMIN);

        requireAssistReasonIfAdmin(isAdmin, request.getAssistReason());

        Registration registration = findById(registrationId);

        ensureStudentOwnsRegistration(currentUser, registration);

        if (registration.getStatus() != RegistrationStatus.DRAFT) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "only DRAFT registrations can be submitted");
        }

        // Validate credit unit limits before submitting
        validateCreditUnitLimits(registration.getTotalCreditUnits());

        if (isAdmin) {
            registration.setAssistedBy(currentUser);
            registration.setAssistReason(request.getAssistReason());
        }

        registration.setStatus(RegistrationStatus.PENDING_DEAN);
        registration.setSubmittedAt(LocalDateTime.now());

        Registration savedRegistration = registrationRepository.save(registration);

        eventPublisher.publishEvent(
                new RegistrationSubmittedEvent(
                        savedRegistration.getId(),
                        savedRegistration.getStudent().getId()
                )
        );

        if (isAdmin) {
            registrationAssistanceAuditService.recordAssistedAction(
                    currentUser, savedRegistration, "REGISTRATION_SUBMITTED",
                    request.getAssistReason(), List.of());
        }

        return buildResponse(savedRegistration);
    }

    @Override
    @Transactional
    public RegistrationResponse approveRegistration(_User currentUser, UUID registrationId, DeanReviewRequest request) {

        if (!RoleChecker.is_dean(currentUser)) {
            throw new ResponseStatusException(
                    currentUser == null ? HttpStatus.UNAUTHORIZED : HttpStatus.FORBIDDEN, "unauthorized request");
        }

        Registration registration = findById(registrationId);

        if (registration.getStatus() !=
                RegistrationStatus.PENDING_DEAN) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "only PENDING_DEAN registrations can be approved");
        }

        userRepository.findByIdForUpdate(registration.getStudent().getId())
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "student not found"));

        StudentProfile studentProfile = getStudentProfile(
                registration.getStudent().getId());

        feeStructureRepository.findBySemesterIdAndProgramId(
                        registration.getSemester().getId(),
                        studentProfile.getProgram().getId())
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Cannot approve: fee structure is not configured for "
                                + studentProfile.getProgram().getName()
                                + " this semester. Ask the Bursar to set fees first."));

        registration.setStatus(RegistrationStatus.APPROVED);
        registration.setDeanReviewAt(LocalDateTime.now());

        if (request != null && request.getRemarks() != null){
            registration.setDeanRemark(request.getRemarks());
        }

        Registration approvedRegistration =
                registrationRepository.save(registration);

        // Auto create tuition account in same transaction
        // If this fails the approval rolls back
        createTuitionAccount(registration);

        eventPublisher.publishEvent(
                new RegistrationApprovedEvent(
                        approvedRegistration.getId(),
                        approvedRegistration.getStudent().getId(),
                        currentUser.getId()
                )
        );

        return buildResponse(approvedRegistration);
    }

    @Override
    @Transactional
    public RegistrationResponse rejectRegistration(_User currentUser, UUID registrationId, DeanReviewRequest request) {
        if (!RoleChecker.is_dean(currentUser)) {
            throw new ResponseStatusException(
                    currentUser == null ? HttpStatus.UNAUTHORIZED : HttpStatus.FORBIDDEN, "unauthorized request");
        }

        Registration registration = findById(registrationId);

        if (registration.getStatus() !=
                RegistrationStatus.PENDING_DEAN) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "only PENDING_DEAN registrations can be rejected");
        }

        // Remarks are mandatory on rejection
        if (request.getRemarks() == null
                || request.getRemarks().isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "remarks are required when rejecting " +
                            "a registration");
        }

        // Status returns to DRAFT — same record
        // Student edits and resubmits
        registration.setStatus(RegistrationStatus.DRAFT);
        registration.setDeanReviewAt(LocalDateTime.now());
        registration.setDeanRemark(request.getRemarks());

        Registration rejectedRegistration =
                registrationRepository.save(registration);

        eventPublisher.publishEvent(
                new RegistrationRejectedEvent(
                        rejectedRegistration.getId(),
                        rejectedRegistration.getStudent().getId(),
                        currentUser.getId(),
                        request.getRemarks()
                )
        );

        return buildResponse(rejectedRegistration);
    }

    @Override
    @Transactional
    public RegistrationResponse clearRegistration(_User currentUser, UUID registrationId) {
        if (!RoleChecker.hasAnyRole(currentUser,
                UserRole.REGISTRAR, UserRole.IT_ADMIN, UserRole.SUPER_ADMIN)) {
            throw new ResponseStatusException(
                    currentUser == null ? HttpStatus.UNAUTHORIZED : HttpStatus.FORBIDDEN,
                    "unauthorized request");
        }

        TuitionAccount account = tuitionRepository
                .findByRegistrationIdWithLock(registrationId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "tuition account not found for this registration"));

        Registration registration = registrationRepository
                .findByIdWithLock(registrationId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "registration not found"));

        if (registration.getStatus() != RegistrationStatus.PENDING_REGISTRAR) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "only PENDING_REGISTRAR registrations can be cleared");
        }

        if ((account.getTuitionAccountStatus() != TuitionAccountStatus.PARTIAL
                && account.getTuitionAccountStatus() != TuitionAccountStatus.PAID)
                || account.getTotalPaid().compareTo(account.getMinimumPayment()) < 0) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "the tuition account minimum payment threshold has not been met");
        }

        registration.setStatus(RegistrationStatus.COMPLETED);
        return buildResponse(registrationRepository.save(registration));
    }

    @Override
    public TuitionEstimateResponse getTuitionEstimate(_User currentUser, UUID registrationId) {
        if (!RoleChecker.hasAnyRole(currentUser,
                UserRole.STUDENT, UserRole.IT_ADMIN,
                UserRole.SUPER_ADMIN)) {
            throw new ResponseStatusException(
                    currentUser == null ? HttpStatus.UNAUTHORIZED : HttpStatus.FORBIDDEN, "unauthorized request");
        }

        Registration registration = findById(registrationId);
        Semester semester = registration.getSemester();

        StudentProfile studentProfile = getStudentProfile(
                registration.getStudent().getId());

        FeeStructure feeStructure = feeStructureRepository
                .findBySemesterIdAndProgramId(
                        semester.getId(),
                        studentProfile.getProgram().getId())
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "fee structure not configured " +
                                "for this semester and program. " +
                                "please contact the bursar"));

        BigDecimal tuitionAmount = feeStructure
                .getCostPerCreditUnit()
                .multiply(BigDecimal.valueOf(
                        registration.getTotalCreditUnits()));

        List<AdminCharge> charges = adminChargeRepository
                .findBySemesterId(semester.getId());

        BigDecimal adminChargesTotal = charges.stream()
                .map(AdminCharge::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        Map<String, BigDecimal> breakdown = charges.stream()
                .collect(Collectors.toMap(
                        AdminCharge::getName,
                        AdminCharge::getAmount));

        BigDecimal grossCharges = tuitionAmount.add(adminChargesTotal);
        CreditAllocation creditAllocation = allocateCredits(
                creditBalanceRepository
                        .findByStudentIdAndIsAppliedFalseOrderByCreatedAtAscIdAsc(
                                registration.getStudent().getId()),
                grossCharges);
        BigDecimal creditCarriedForward = creditAllocation.appliedAmount();
        BigDecimal estimatedTotal = grossCharges.subtract(creditCarriedForward);

        int minPaymentPercentage = systemConfigService.getIntValue(
                SystemConfigKeys.MIN_PAYMENT_PERCENTAGE);

        BigDecimal minimumPayment = estimatedTotal
                .multiply(BigDecimal.valueOf(minPaymentPercentage))
                .divide(BigDecimal.valueOf(100))
                .setScale(2, RoundingMode.CEILING);

        return TuitionEstimateResponse.builder()
                .totalCreditUnits(registration.getTotalCreditUnits())
                .costPerCreditUnit(feeStructure.getCostPerCreditUnit())
                .tuitionAmount(tuitionAmount)
                .adminChargesTotal(adminChargesTotal)
                .adminChargesBreakdown(breakdown)
                .creditCarriedForward(creditCarriedForward)
                .remainingCredit(creditAllocation.remainingAmount())
                .estimatedTotal(estimatedTotal)
                .minimumPayment(minimumPayment)
                .build();
    }

    @Override
    @Transactional
    public BulkAddCourseResponse addCourses(_User currentUser, UUID registrationId, BulkAddCourseRequest request) {

        if (request == null){
            request = new BulkAddCourseRequest();
        }
        if (!RoleChecker.hasAnyRole(currentUser,
                UserRole.STUDENT, UserRole.IT_ADMIN,
                UserRole.SUPER_ADMIN)) {
            throw new ResponseStatusException(
                    currentUser == null ? HttpStatus.UNAUTHORIZED : HttpStatus.FORBIDDEN, "unauthorized request");
        }

        boolean isAdmin = RoleChecker.hasAnyRole(currentUser,
                UserRole.IT_ADMIN, UserRole.SUPER_ADMIN);

        requireAssistReasonIfAdmin(isAdmin, request.getAssistReason());

        Registration registration = findById(registrationId);

        ensureStudentOwnsRegistration(currentUser, registration);

        // Only DRAFT registrations can be modified
        if (registration.getStatus() != RegistrationStatus.DRAFT) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "only DRAFT registrations can be modified. " +
                            "current status: " + registration.getStatus());
        }

        // Synchronize compulsory carryovers before processing requested courses,
        // so request ordering cannot consume units needed by required courses.
        Set<UUID> synchronizedCarryoverIds = autoAddCarryoverCourses(
                registration, registration.getStudent());

        // Get student profile once — reused for all course checks
        StudentProfile studentProfile = getStudentProfile(
                registration.getStudent().getId());

        List<UUID> added = new ArrayList<>();
        List<BulkAddCourseResponse.FailedCourse> failed =
                new ArrayList<>();

        int totalUnitsAddedThisCall = 0;
        Set<UUID> reportedAddedIds = new HashSet<>();

        for (UUID courseId : request.getCourseIds()) {

            try {
                Course course = courseRepository
                        .findById(courseId)
                        .orElseThrow(() ->
                                new ResponseStatusException(
                                        HttpStatus.NOT_FOUND,
                                        "course not found"));

                // Level check
                if (!course.getLevel()
                        .equals(studentProfile.getLevel())) {
                    failed.add(buildFailedCourse(courseId,
                            course.getCourseCode(),
                            "course level " + course.getLevel() +
                                    " does not match student level " +
                                    studentProfile.getLevel()));
                    continue;
                }

                // Classification uses the course's original semester and the
                // student's outstanding grade history before ordinary-only checks.
                boolean carryover = isCarryoverEligible(
                        registration.getStudent(), course,
                        registration.getSemester());

                if (registration.getSemester().getSemesterType() == SemesterType.SUMMER
                        && !carryover) {
                    failed.add(buildFailedCourse(courseId,
                            course.getCourseCode(),
                            "SUMMER registration accepts carryover courses only"));
                    continue;
                }
                if (registration.getSemester().getSemesterType() != SemesterType.SUMMER
                        && course.getSemesterType()
                        != registration.getSemester().getSemesterType()) {
                    failed.add(buildFailedCourse(courseId,
                            course.getCourseCode(),
                            "course " + course.getCourseCode() +
                                    " belongs to " + course.getSemesterType() +
                                    " semester. current semester is " +
                                    registration.getSemester().getSemesterType()));
                    continue;
                }

                // Department restriction check
                if (!carryover && course.getIsDepartmentRestricted()) {
                    UUID studentDeptId = studentProfile
                            .getDepartment().getId();
                    UUID courseDeptId = course
                            .getDepartment().getId();

                    if (!studentDeptId.equals(courseDeptId)) {
                        failed.add(buildFailedCourse(courseId,
                                course.getCourseCode(),
                                "course " + course.getCourseCode() +
                                        " is restricted to " +
                                        course.getDepartment().getName() +
                                        " department students only"));
                        continue;
                    }
                }

                // Duplicate check
                if (registrationItemRepository
                        .existsByRegistrationIdAndCourseId(
                                registrationId, courseId)) {
                    if (synchronizedCarryoverIds.contains(courseId)
                            && reportedAddedIds.add(courseId)) {
                        added.add(courseId);
                        continue;
                    }
                    failed.add(buildFailedCourse(courseId,
                            course.getCourseCode(),
                            "course already added " +
                                    "to this registration"));
                    continue;
                }

                // Credit unit limit check
                // Considers units already in the registration
                // plus units added so far in this bulk call
                int projectedTotal =
                        registration.getTotalCreditUnits()
                                + totalUnitsAddedThisCall
                                + course.getCreditUnits();

                if (projectedTotal > getMaxCreditUnits()) {
                    failed.add(buildFailedCourse(courseId,
                            course.getCourseCode(),
                            "adding this course would exceed " +
                                    "the maximum of " +
                                    getMaxCreditUnits() +
                                    " credit units. " +
                                    "projected total: " + projectedTotal));
                    continue;
                }

                // All checks passed — add the course
                RegistrationItem item = RegistrationItem.builder()
                        .registration(registration)
                        .course(course)
                        .isCarryOver(carryover)
                        .isDroppable(!carryover)
                        .build();

                registrationItemRepository.save(item);
                added.add(courseId);
                reportedAddedIds.add(courseId);
                totalUnitsAddedThisCall += course.getCreditUnits();

            } catch (ResponseStatusException e) {
                failed.add(buildFailedCourse(
                        courseId, "UNKNOWN", e.getReason()));
            }
        }

        // Update total credit units once after all courses processed
        if (totalUnitsAddedThisCall > 0) {
            registration.setTotalCreditUnits(
                    registration.getTotalCreditUnits()
                            + totalUnitsAddedThisCall);
            registrationRepository.save(registration);
        }

        if (isAdmin && !added.isEmpty()) {
            registrationAssistanceAuditService.recordAssistedAction(
                    currentUser, registration, "REGISTRATION_COURSES_BULK_ADDED",
                    request.getAssistReason(), added);
        }

        return BulkAddCourseResponse.builder()
                .added(added)
                .failed(failed)
                .totalCreditUnits(registration.getTotalCreditUnits())
                .registration(buildResponse(registration))
                .build();
    }

    @Override
    @Transactional
    public AddDropResponse addCourseDuringAddDrop(_User currentUser, UUID registrationId, AddDropCourseRequest request) {

        if (request == null){
            request = new AddDropCourseRequest();
        }
        if (!RoleChecker.hasAnyRole(currentUser,
                UserRole.STUDENT, UserRole.IT_ADMIN,
                UserRole.SUPER_ADMIN)) {
            throw new ResponseStatusException(
                    currentUser == null ? HttpStatus.UNAUTHORIZED : HttpStatus.FORBIDDEN, "unauthorized request");
        }

        boolean isAdmin = RoleChecker.hasAnyRole(currentUser,
                UserRole.IT_ADMIN, UserRole.SUPER_ADMIN);

        requireAssistReasonIfAdmin(isAdmin, request.getAssistReason());

        TuitionAccount account = tuitionRepository
                .findByRegistrationIdWithLock(registrationId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "tuition account not found for this registration"));
        BigDecimal previousTotalDue = account.getTotalDue();

        Registration registration = findById(registrationId);

        ensureStudentOwnsRegistration(currentUser, registration);

        // Add/drop remains available while approved or awaiting clearance.
        if (registration.getStatus() != RegistrationStatus.APPROVED &&
                registration.getStatus() != RegistrationStatus.PENDING_REGISTRAR &&
                registration.getStatus() !=
                        RegistrationStatus.COMPLETED) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "add/drop is only allowed on APPROVED, " +
                            "PENDING_REGISTRAR, or COMPLETED registrations. current status: " +
                            registration.getStatus());
        }

        // Check add/drop window is open
        validateAddDropWindow(registration.getSemester());

        Course course = courseRepository
                .findById(request.getCourseId())
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "course not found"));

        StudentProfile studentProfile = getStudentProfile(
                registration.getStudent().getId());

        boolean carryover = isCarryoverEligible(registration.getStudent(), course,
                registration.getSemester());

        // Run all course validations
        validateCourseForRegistration(
                course, studentProfile, registration,
                registrationId, carryover);

        // Add the course to registration
        RegistrationItem item = RegistrationItem.builder()
                .registration(registration)
                .course(course)
                .isCarryOver(carryover)
                .isDroppable(!carryover)
                .build();

        registrationItemRepository.save(item);

        eventPublisher.publishEvent(
                new AddDropCourseEvent(
                        registration.getId(),
                        registration.getStudent().getId(),
                        course.getCourseCode(),
                        currentUser.getId(),
                        true
                )
        );

        // Update total credit units
        registration.setTotalCreditUnits(
                registration.getTotalCreditUnits()
                        + course.getCreditUnits());
        registrationRepository.save(registration);

        // Recalculate tuition — adding units increases the bill
        BigDecimal additionalTuition = recalculateTuitionForAddDrop(
                account, registration, studentProfile);

        reconcileCurrentSemesterCredit(registration, account);

        BigDecimal newTotalDue = account.getTotalDue();
        BigDecimal difference = newTotalDue.subtract(previousTotalDue);

        if (isAdmin) {
            registrationAssistanceAuditService.recordAssistedAction(
                    currentUser, registration, "REGISTRATION_COURSE_ADDED_DURING_ADD_DROP",
                    request.getAssistReason(), List.of(course.getId()));
        }

        log.info("Course {} added during add/drop for " +
                        "registration {}. Additional charge: ₦{}",
                course.getCourseCode(),
                registrationId,
                difference);

        return AddDropResponse.builder()
                .registration(buildResponse(registration))
                .previousTotalDue(previousTotalDue)
                .newTotalDue(newTotalDue)
                .difference(difference)
                .message("course " + course.getCourseCode() +
                        " added successfully. " +
                        "additional payment of ₦" + difference +
                        " is required.")
                .build();
    }

    @Override
    @Transactional
    public AddDropResponse dropCourseDuringAddDrop(_User currentUser, UUID registrationId, UUID courseId, String assistReason) {

            if (!RoleChecker.hasAnyRole(currentUser,
                    UserRole.STUDENT, UserRole.IT_ADMIN,
                    UserRole.SUPER_ADMIN)) {
                throw new ResponseStatusException(
                        currentUser == null ? HttpStatus.UNAUTHORIZED : HttpStatus.FORBIDDEN, "unauthorized request");
            }

            boolean isAdmin = RoleChecker.hasAnyRole(currentUser,
                    UserRole.IT_ADMIN, UserRole.SUPER_ADMIN);

            requireAssistReasonIfAdmin(isAdmin, assistReason);

            TuitionAccount account = tuitionRepository
                    .findByRegistrationIdWithLock(registrationId)
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.NOT_FOUND,
                            "tuition account not found for this registration"));
            BigDecimal previousTotalDue = account.getTotalDue();

            Registration registration = findById(registrationId);

            ensureStudentOwnsRegistration(currentUser, registration);

            // Add/drop remains available while approved or awaiting clearance.
            if (registration.getStatus() != RegistrationStatus.APPROVED &&
                    registration.getStatus() != RegistrationStatus.PENDING_REGISTRAR &&
                    registration.getStatus() !=
                            RegistrationStatus.COMPLETED) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "add/drop is only allowed on APPROVED, " +
                                "PENDING_REGISTRAR, or COMPLETED registrations. current status: " +
                                registration.getStatus());
            }

            // Check window is open
            validateAddDropWindow(registration.getSemester());

            // Find the course in this registration
            RegistrationItem item = registrationItemRepository
                    .findByRegistrationIdAndCourseId(
                            registrationId, courseId)
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.NOT_FOUND,
                            "course not found in this registration"));

            // Carryover courses cannot be dropped
            if (Boolean.TRUE.equals(item.getIsCarryOver())
                    || !Boolean.TRUE.equals(item.getIsDroppable())) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "carryover courses cannot be dropped");
            }

            // Credit unit minimum check
            int newTotalUnits = registration.getTotalCreditUnits()
                    - item.getCourse().getCreditUnits();

            int minUnits = systemConfigService.getIntValue(
                    SystemConfigKeys.MIN_CREDIT_UNITS);

            if (newTotalUnits < minUnits) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "dropping this course would bring your " +
                                "total credit units to " + newTotalUnits +
                                " which is below the minimum of " + minUnits);
            }

            String courseCode = item.getCourse().getCourseCode();
            int droppedUnits = item.getCourse().getCreditUnits();

            // Remove the course
            registrationItemRepository.delete(item);

            // Update credit units
            registration.setTotalCreditUnits(newTotalUnits);
            registrationRepository.save(registration);

            eventPublisher.publishEvent(
                    new AddDropCourseEvent(
                            registration.getId(),
                            registration.getStudent().getId(),
                            courseCode,
                            currentUser.getId(),
                            false
                    )
            );

            // Recalculate tuition account figures
            StudentProfile studentProfile = getStudentProfile(
                    registration.getStudent().getId());

            recalculateTuitionForAddDrop(
                    account, registration, studentProfile);

        BigDecimal newTotalDue = account.getTotalDue();


        // Credit is based on what student actually PAID
        // vs what they now OWE after the drop
        // Not just the difference in totalDue
        BigDecimal refundAmount = previousTotalDue
                .subtract(newTotalDue);

        BigDecimal creditToGenerate = reconcileCurrentSemesterCredit(registration, account);

        if (creditToGenerate.compareTo(BigDecimal.ZERO) > 0) {
            log.info("Credit balance of ₦{} created for student {} " +
                            "after dropping course {} during add/drop",
                    creditToGenerate,
                    registration.getStudent().getId(),
                    courseCode);
        }

        // Build appropriate message based on scenario
//        String message;
//        if (creditToGenerate.compareTo(BigDecimal.ZERO) > 0) {
//            message = "course " + courseCode +
//                    " dropped successfully. " +
//                    "₦" + creditToGenerate +
//                    " credit has been added to your account " +
//                    "and will be applied to your next semester fees.";
//        } else {
//            message = "course " + courseCode +
//                    " dropped successfully. " +
//                    "your new total fees are ₦" + newTotalDue;
//        }

        String message = creditToGenerate.compareTo(BigDecimal.ZERO) > 0
                ? "Course dropped successfully. ₦" + creditToGenerate + " has been added as a credit balance for next semester."
                : "Course dropped successfully. Your outstanding balance has been reduced by ₦" + refundAmount + ".";

        if (isAdmin) {
            registrationAssistanceAuditService.recordAssistedAction(
                    currentUser, registration, "REGISTRATION_COURSE_DROPPED_DURING_ADD_DROP",
                    assistReason, List.of(courseId));
        }

        log.info("Course {} dropped during add/drop for " +
                        "registration {}. Credit generated: ₦{}",
                courseCode, registrationId, creditToGenerate);

        return AddDropResponse.builder()
                .registration(buildResponse(registration))
                .previousTotalDue(previousTotalDue)
                .newTotalDue(newTotalDue)
                .difference(refundAmount.negate())
                .message(message)
                .build();

    }


    private _User resolveStudent(CreateRegistrationRequest request, _User currentUser, boolean isAdmin) {

        if (isAdmin) {
            if (request.getStudentId() == null) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Student id is required when creating " +
                                "registration on behalf of a student");
            }
            _User student = userRepository.findById(request.getStudentId())
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.NOT_FOUND,
                            "Student not found"));

            if (student.getUserRole() != UserRole.STUDENT){
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "selected user is not a student"
                );
            }

            return student;
        }

        return currentUser;
    }

    private boolean isItAdmin(_User user) {
        return user.getUserRole() == UserRole.IT_ADMIN ||
                user.getUserRole() == UserRole.SUPER_ADMIN;
    }

    private void requireAssistReasonIfAdmin(boolean isAdmin, String assistReason) {
        if (isAdmin && (assistReason == null || assistReason.isBlank())) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "assist reason is required for assisted registration operations");
        }
    }

    private Registration findById(UUID id) {
        return registrationRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Registration not found"));
    }

    private void checkOutstandingBalance(UUID studentId) {
        boolean hasBalance = tuitionRepository
                .findByStudentId(studentId)
                .stream()
                .anyMatch(account -> account.getBalance()
                        .compareTo(BigDecimal.ZERO) > 0);

        if (hasBalance) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "You have an outstanding tuition balance " +
                            "from a previous semester. " +
                            "Please clear your balance before registering.");
        }
    }

    Set<UUID> autoAddCarryoverCourses(Registration registration, _User student) {

        List<RegistrationItem> existingItems = registrationItemRepository
                .findByRegistrationId(registration.getId());
        Set<UUID> existingCourseIds = existingItems.stream()
                .map(item -> item.getCourse().getId())
                .collect(Collectors.toSet());
        Map<UUID, RegistrationItem> existingItemsByCourse = existingItems.stream()
                .collect(Collectors.toMap(item -> item.getCourse().getId(), item -> item,
                        (first, duplicate) -> first));
        Map<UUID, Course> compulsoryCarryovers = new LinkedHashMap<>();
        existingItems.stream()
                .filter(item -> Boolean.TRUE.equals(item.getIsCarryOver()))
                .forEach(item -> compulsoryCarryovers.put(
                        item.getCourse().getId(), item.getCourse()));

        List<StudentGrade> studentGrades = studentGradeRepository
                .findByStudentId(student.getId());
        List<StudentGrade> failedGrades = studentGrades.stream()
                .filter(g -> FAILING_GRADES.contains(g.getGrade()))
                .toList();

        if (failedGrades.isEmpty() && compulsoryCarryovers.isEmpty()) return Set.of();

        List<Course> missingCarryovers = new ArrayList<>();
        List<RegistrationItem> carryoversToPromote = new ArrayList<>();
        Set<UUID> addedCourseIds = new HashSet<>();

        StudentProfile studentProfile = getStudentProfile(student.getId());

        for (StudentGrade failedGrade : failedGrades) {
            UUID courseId = failedGrade.getCourse().getId();

            if (!addedCourseIds.add(courseId)) continue;

            if (!isCarryoverSemesterEligible(failedGrade.getCourse(),
                    registration.getSemester())) continue;

            if (!isOutstandingCarryover(studentGrades, courseId)) continue;

            Course course = failedGrade.getCourse();
            if (!course.getLevel().equals(studentProfile.getLevel())) continue;

            compulsoryCarryovers.putIfAbsent(courseId, course);
            RegistrationItem existingItem = existingItemsByCourse.get(courseId);
            if (existingItem != null
                    && !Boolean.TRUE.equals(existingItem.getIsCarryOver())) {
                carryoversToPromote.add(existingItem);
            }
            boolean alreadyRegistered = existingCourseIds.contains(courseId)
                    || registrationItemRepository.existsByRegistrationIdAndCourseId(
                    registration.getId(), courseId);
            if (!alreadyRegistered) {
                missingCarryovers.add(course);
            }
        }

        if (compulsoryCarryovers.isEmpty()) return Set.of();

        int totalCarryoverUnits = compulsoryCarryovers.values().stream()
                .mapToInt(Course::getCreditUnits)
                .sum();
        int maximumCreditUnits = getMaxCreditUnits();
        if (totalCarryoverUnits > maximumCreditUnits) {
            List<CarryoverCreditLimitException.CourseDetail> details =
                    compulsoryCarryovers.values().stream()
                            .map(course -> new CarryoverCreditLimitException.CourseDetail(
                                    course.getId(), course.getCourseCode(),
                                    course.getTitle(), course.getCreditUnits()))
                            .toList();
            throw new CarryoverCreditLimitException(maximumCreditUnits,
                    totalCarryoverUnits, details);
        }

        Set<UUID> newlySynchronizedIds = new LinkedHashSet<>();
        for (RegistrationItem item : carryoversToPromote) {
            item.setIsCarryOver(true);
            item.setIsDroppable(false);
            registrationItemRepository.save(item);
            newlySynchronizedIds.add(item.getCourse().getId());
        }
        for (Course course : missingCarryovers) {
            RegistrationItem item = RegistrationItem.builder()
                    .registration(registration)
                    .course(course)
                    .isCarryOver(true)
                    .isDroppable(false)
                    .build();
            registrationItemRepository.save(item);
            newlySynchronizedIds.add(course.getId());
        }

        int newlyAddedUnits = missingCarryovers.stream()
                .mapToInt(Course::getCreditUnits)
                .sum();
        if (newlyAddedUnits > 0) {
            registration.setTotalCreditUnits(
                    registration.getTotalCreditUnits() + newlyAddedUnits);
            registrationRepository.save(registration);
        }
        return newlySynchronizedIds;
    }

    private RegistrationItemResponse toItemResponse(
            RegistrationItem item) {
        return RegistrationItemResponse.builder()
                .registrationItemId(item.getId())
                .courseId(item.getCourse().getId())
                .courseCode(item.getCourse().getCourseCode())
                .courseTitle(item.getCourse().getTitle())
                .creditUnits(item.getCourse().getCreditUnits())
                .courseType(item.getCourse().getCourseType().name())
                .isCarryover(item.getIsCarryOver())
                .isDroppable(item.getIsDroppable())
                .build();
    }

    private RegistrationResponse buildResponse(
            Registration registration) {
        return buildResponse(registration, tuitionAccountIds(List.of(registration)));
    }

    private RegistrationResponse buildResponse(Registration registration, Map<UUID, UUID> tuitionIds) {

        List<RegistrationItemResponse> courses =
                registrationItemRepository
                        .findByRegistrationId(registration.getId())
                        .stream()
                        .map(RegistrationMapper::toItemDto)
                        .toList();

        String matricNumber = studentProfileRepository
                .findById(registration.getStudent().getId())
                .map(StudentProfile::getMatricNumber)
                .orElse("N/A");

        return RegistrationMapper.toDto(
                registration, matricNumber, courses, tuitionIds.get(registration.getId()));
    }

    private Map<UUID, UUID> tuitionAccountIds(List<Registration> registrations) {
        if (registrations.isEmpty()) return Map.of();
        return tuitionRepository.findByRegistrationIdIn(
                        registrations.stream().map(Registration::getId).toList())
                .stream()
                .collect(Collectors.toMap(account -> account.getRegistration().getId(),
                        account -> account.getId()));
    }

    void validateCourseForRegistration(Course course, StudentProfile studentProfile, Registration registration,
                                               UUID registrationId, boolean isCarryover) {
        // Level must match student level
        if (!course.getLevel().equals(studentProfile.getLevel())) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "course level " + course.getLevel() +
                            " does not match student level " +
                            studentProfile.getLevel());
        }

        // Carryover courses bypass semester type
        // and department restriction checks
        if (!isCarryover) {

            // Semester type check — skip for SUMMER
            // Summer only has carryover courses
            if (registration.getSemester().getSemesterType() != SemesterType.SUMMER) {

                if (course.getSemesterType() != registration.getSemester().getSemesterType()) {
                    throw new ResponseStatusException(
                            HttpStatus.BAD_REQUEST,
                            "course " + course.getCourseCode() +
                                    " belongs to " +
                                    course.getSemesterType() +
                                    " semester. current active semester is " +
                                    registration.getSemester()
                                            .getSemesterType());
                }
            } else {
                validateSummerCourseEligibility(course, registration);
            }

            // Department restriction check
            if (course.getIsDepartmentRestricted()) {
                UUID studentDeptId = studentProfile.getDepartment().getId();
                UUID courseDeptId = course.getDepartment().getId();

                if (!studentDeptId.equals(courseDeptId)) {
                    throw new ResponseStatusException(
                            HttpStatus.BAD_REQUEST,
                            "course " + course.getCourseCode() +
                                    " is restricted to " +
                                    course.getDepartment().getName() +
                                    " department students only");
                }
            }
        }

        // Duplicate check — always enforced
        // even for carryovers
        if (registrationItemRepository
                .existsByRegistrationIdAndCourseId(
                        registrationId, course.getId())) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "course already added to this registration");
        }

        // Credit unit limit check — always enforced
        int projectedTotal = registration.getTotalCreditUnits()
                + course.getCreditUnits();

        if (projectedTotal > getMaxCreditUnits()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "adding this course would exceed the maximum " +
                            "of " + getMaxCreditUnits() + " credit units. " +
                            "projected total: " + projectedTotal);
        }
    }

    private void validateSummerCourseEligibility(Course course,
                                                  Registration registration) {
        if (registration.getSemester().getSemesterType() == SemesterType.SUMMER
                && !isCarryoverEligible(registration.getStudent(), course,
                registration.getSemester())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "SUMMER registration accepts carryover courses only");
        }
    }

    boolean isCarryoverEligible(_User student, Course course,
                                        Semester registrationSemester) {
        if (!isCarryoverSemesterEligible(course, registrationSemester)) {
            return false;
        }

        List<StudentGrade> grades = studentGradeRepository
                .findByStudentId(student.getId());
        return isOutstandingCarryover(grades, course.getId());
    }

    private boolean isOutstandingCarryover(List<StudentGrade> grades,
                                           UUID courseId) {
        boolean failed = grades.stream().anyMatch(grade ->
                grade.getCourse().getId().equals(courseId)
                        && FAILING_GRADES.contains(grade.getGrade()));
        boolean completed = grades.stream().anyMatch(grade ->
                grade.getCourse().getId().equals(courseId)
                        && !FAILING_GRADES.contains(grade.getGrade()));
        return failed && !completed;
    }

    private boolean isCarryoverSemesterEligible(Course course,
                                                Semester registrationSemester) {
        return registrationSemester.getSemesterType() == SemesterType.SUMMER
                || course.getSemesterType()
                == registrationSemester.getSemesterType();
    }

    private int getMaxCreditUnits() {
        return systemConfigService
                .getIntValue(SystemConfigKeys.MAX_CREDIT_UNITS);
    }

    private int getMinCreditUnits() {
        return systemConfigService
                .getIntValue(SystemConfigKeys.MIN_CREDIT_UNITS);
    }

    private void validateCreditUnitLimits(Integer totalCreditUnits) {
        int max = getMaxCreditUnits();
        int min = getMinCreditUnits();

        if (totalCreditUnits < min) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "total credit units (" + totalCreditUnits +
                            ") is below the minimum of " + min);
        }

        if (totalCreditUnits > max) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "total credit units (" + totalCreditUnits +
                            ") exceeds the maximum of " + max);
        }
    }

    private void createTuitionAccount(Registration registration) {

        StudentProfile studentProfile = getStudentProfile(
                registration.getStudent().getId());

        FeeStructure feeStructure = feeStructureRepository
                .findBySemesterIdAndProgramId(
                        registration.getSemester().getId(),
                        studentProfile.getProgram().getId())
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "fee structure not configured for this " +
                                "semester and program. " +
                                "approval cannot proceed. " +
                                "please ask the bursar to configure fees."));

        // Tuition = credit units × cost per unit
        BigDecimal tuitionAmount = feeStructure
                .getCostPerCreditUnit()
                .multiply(BigDecimal.valueOf(
                        registration.getTotalCreditUnits()));

        // Sum all flat admin charges for this semester
        List<AdminCharge> charges = adminChargeRepository
                .findBySemesterId(
                        registration.getSemester().getId());

        BigDecimal adminChargesTotal = charges.stream()
                .map(AdminCharge::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        // Find unapplied credit balances from prior semesters
        List<CreditBalance> unappliedCredits =
                creditBalanceRepository.findUnappliedByStudentIdForUpdate(
                        registration.getStudent().getId());
        BigDecimal grossCharges = tuitionAmount.add(adminChargesTotal);
        CreditAllocation creditAllocation = allocateCredits(
                unappliedCredits, grossCharges);
        BigDecimal creditCarriedForward = creditAllocation.appliedAmount();
        BigDecimal totalDue = grossCharges.subtract(creditCarriedForward);

        int minPaymentPercentage = systemConfigService.getIntValue(
                SystemConfigKeys.MIN_PAYMENT_PERCENTAGE);

        BigDecimal minimumPayment = totalDue
                .multiply(BigDecimal.valueOf(minPaymentPercentage))
                .divide(BigDecimal.valueOf(100))
                .setScale(2, RoundingMode.CEILING);

        TuitionAccount tuitionAccount = TuitionAccount.builder()
                .registration(registration)
                .student(registration.getStudent())
                .semester(registration.getSemester())
                .tuitionAmount(tuitionAmount)
                .adminChargesTotal(adminChargesTotal)
                .waiverAmount(BigDecimal.ZERO)
                .creditCarriedForward(creditCarriedForward)
                .totalDue(totalDue)
                .totalPaid(BigDecimal.ZERO)
                .minimumPayment(minimumPayment)
                .balance(totalDue)
                .tuitionAccountStatus(
                        creditCarriedForward.signum() > 0
                                && totalDue.compareTo(BigDecimal.ZERO) == 0
                                ? TuitionAccountStatus.PAID
                                : TuitionAccountStatus.PENDING)
                .build();

        tuitionRepository.save(tuitionAccount);

        applyCreditAllocation(creditAllocation);

        if (tuitionAccount.getTuitionAccountStatus() == TuitionAccountStatus.PAID) {
            tuitionAccountDomainService
                    .queueRegistrationForRegistrarIfEligible(tuitionAccount);
        }
    }

    private StudentProfile getStudentProfile(UUID studentId) {
        return studentProfileRepository.findById(studentId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "student profile not found"));
    }

    private BulkAddCourseResponse.FailedCourse buildFailedCourse(
            UUID courseId, String courseCode, String reason) {
        return BulkAddCourseResponse.FailedCourse.builder()
                .courseId(courseId)
                .courseCode(courseCode)
                .reason(reason)
                .build();
    }

    private void validateAddDropWindow(Semester semester) {
        LocalDate today = LocalDate.now();

        // Dean must have configured the window first
        if (semester.getAddDropStart() == null ||
                semester.getAddDropEnd() == null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "add/drop window has not been configured " +
                            "for this semester. contact the Dean.");
        }

        // Too early — window has not opened yet
        if (today.isBefore(semester.getAddDropStart())) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "add/drop window has not opened yet. " +
                            "it opens on " + semester.getAddDropStart());
        }

        // Too late — window has closed
        if (today.isAfter(semester.getAddDropEnd())) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "add/drop window has closed. " +
                            "it closed on " + semester.getAddDropEnd());
        }
    }

    private BigDecimal recalculateTuitionForAddDrop(
            TuitionAccount account,
            Registration registration,
            StudentProfile studentProfile) {

        // Get current fee structure for this program/semester
        FeeStructure feeStructure = feeStructureRepository
                .findBySemesterIdAndProgramId(
                        registration.getSemester().getId(),
                        studentProfile.getProgram().getId())
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "fee structure not found for this semester"));

        // Recalculate tuition based on NEW credit unit count
        BigDecimal newTuitionAmount = feeStructure
                .getCostPerCreditUnit()
                .multiply(BigDecimal.valueOf(
                        registration.getTotalCreditUnits()));

        account.setTuitionAmount(newTuitionAmount);

        // Recalculate total due
        // total_due = tuition + admin_charges
        //             - waiver_amount - credit_carried_forward
        BigDecimal newTotalDue = newTuitionAmount
                .add(account.getAdminChargesTotal())
                .subtract(account.getWaiverAmount())
                .subtract(account.getCreditCarriedForward());

        if (newTotalDue.compareTo(BigDecimal.ZERO) < 0) {
            newTotalDue = BigDecimal.ZERO;
        }

        account.setTotalDue(newTotalDue);

        // Recalculate minimum payment
        int minPercentage = waiverRepository
                .findByTuitionAccountId(account.getId())
                .map(Waiver::getAllowedPaymentPercentage)
                .orElseGet(() -> systemConfigService.getIntValue(
                        SystemConfigKeys.MIN_PAYMENT_PERCENTAGE));

        BigDecimal newMinimumPayment = newTotalDue
                .multiply(BigDecimal.valueOf(minPercentage))
                .divide(BigDecimal.valueOf(100))
                .setScale(2, RoundingMode.CEILING);

        account.setMinimumPayment(newMinimumPayment);

        // Recalculate balance — what is still owed
        BigDecimal newBalance = newTotalDue
                .subtract(account.getTotalPaid());

        if (newBalance.compareTo(BigDecimal.ZERO) < 0) {
            newBalance = BigDecimal.ZERO;
        }

        account.setBalance(newBalance);

        if (newBalance.compareTo(BigDecimal.ZERO) == 0) {
            // Either fully paid or overpaid
            // Both result in zero balance
            account.setTuitionAccountStatus(TuitionAccountStatus.PAID);

        } else if (account.getTotalPaid().compareTo(
                newMinimumPayment) >= 0) {
            // Still meets minimum threshold
            account.setTuitionAccountStatus(TuitionAccountStatus.PARTIAL);

        } else {
            // Dropping a course reduced total due but
            // student has not yet met minimum payment
            // on the new amount
            account.setTuitionAccountStatus(TuitionAccountStatus.ADJUSTED);
        }

        tuitionRepository.save(account);

        return newTotalDue;
    }

    private BigDecimal reconcileCurrentSemesterCredit(
            Registration registration,
            TuitionAccount account) {

        List<CreditBalance> semesterCredits = creditBalanceRepository
                .findByStudentIdAndSourceSemesterId(
                        registration.getStudent().getId(),
                        registration.getSemester().getId());

        BigDecimal appliedCredit = semesterCredits.stream()
                .filter(credit -> Boolean.TRUE.equals(credit.getIsApplied()))
                .map(CreditBalance::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        List<CreditBalance> availableCredits = semesterCredits.stream()
                .filter(credit -> !Boolean.TRUE.equals(credit.getIsApplied()))
                .toList();

        BigDecimal targetAvailableCredit = account.getTotalPaid()
                .subtract(account.getTotalDue())
                .subtract(appliedCredit)
                .max(BigDecimal.ZERO);

        BigDecimal existingAvailableCredit = availableCredits.stream()
                .map(CreditBalance::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        BigDecimal creditDifference = targetAvailableCredit.subtract(existingAvailableCredit);
        if (creditDifference.compareTo(BigDecimal.ZERO) > 0) {
            if (availableCredits.isEmpty()) {
                createCreditBalance(
                        registration.getStudent(),
                        registration.getSemester(),
                        creditDifference);
            } else {
                CreditBalance credit = availableCredits.get(0);
                credit.setAmount(credit.getAmount().add(creditDifference));
                creditBalanceRepository.save(credit);
            }
        } else if (creditDifference.compareTo(BigDecimal.ZERO) < 0) {
            BigDecimal excessCredit = creditDifference.abs();
            for (CreditBalance credit : availableCredits) {
                BigDecimal reduction = credit.getAmount().min(excessCredit);
                if (reduction.compareTo(BigDecimal.ZERO) > 0) {
                    credit.setAmount(credit.getAmount().subtract(reduction));
                    creditBalanceRepository.save(credit);
                    excessCredit = excessCredit.subtract(reduction);
                }
                if (excessCredit.compareTo(BigDecimal.ZERO) == 0) {
                    break;
                }
            }
        }

        return creditDifference.max(BigDecimal.ZERO);
    }


    private TuitionAccount getTuitionAccount(UUID registrationId) {
        return tuitionRepository
                .findByRegistrationId(registrationId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "tuition account not found for " +
                                "this registration"));
    }

    private void ensureStudentOwnsRegistration(_User currentUser, Registration registration) {
        if (RoleChecker.is_student(currentUser) &&
                !registration.getStudent().getId().equals(currentUser.getId())) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "you can only perform this action on your own registration");
        }
    }

    private void createCreditBalance(
            _User student,
            Semester sourceSemester,
            BigDecimal amount) {

        createCreditBalance(student, sourceSemester, null, amount);
    }

    private void createCreditBalance(
            _User student,
            Semester sourceSemester,
            Semester targetSemester,
            BigDecimal amount) {
        if (amount.compareTo(BigDecimal.ZERO) <= 0) {
            return;
        }

        CreditBalance creditBalance = CreditBalance.builder()
                .student(student)
                .sourceSemester(sourceSemester)
                .targetSemester(targetSemester)
                .amount(amount)
                .isApplied(false)
                .build();

        creditBalanceRepository.save(creditBalance);

        log.info("Credit balance of ₦{} created for student {} " +
                        "from semester {}",
                amount,
                student.getId(),
                sourceSemester.getId());

    }

    private CreditAllocation allocateCredits(
            List<CreditBalance> credits,
            BigDecimal grossCharges) {
        BigDecimal chargesRemaining = grossCharges;
        BigDecimal totalAvailable = BigDecimal.ZERO;
        List<CreditAllocationEntry> entries = new ArrayList<>();

        for (CreditBalance credit : credits) {
            BigDecimal amount = credit.getAmount();
            totalAvailable = totalAvailable.add(amount);

            if (chargesRemaining.compareTo(BigDecimal.ZERO) <= 0
                    || amount.compareTo(BigDecimal.ZERO) <= 0) {
                continue;
            }

            BigDecimal appliedAmount = amount.min(chargesRemaining);
            BigDecimal remainingAmount = amount.subtract(appliedAmount);
            entries.add(new CreditAllocationEntry(
                    credit, appliedAmount, remainingAmount));
            chargesRemaining = chargesRemaining.subtract(appliedAmount);
        }

        return new CreditAllocation(
                entries,
                grossCharges.subtract(chargesRemaining),
                totalAvailable.subtract(grossCharges.subtract(chargesRemaining)));
    }

    private void applyCreditAllocation(CreditAllocation allocation) {
        LocalDateTime appliedAt = LocalDateTime.now();

        for (CreditAllocationEntry entry : allocation.entries()) {
            CreditBalance credit = entry.credit();
            credit.setAmount(entry.appliedAmount());
            credit.setIsApplied(true);
            credit.setAppliedAt(appliedAt);
            creditBalanceRepository.save(credit);

            if (entry.remainingAmount().compareTo(BigDecimal.ZERO) > 0) {
                createCreditBalance(
                        credit.getStudent(),
                        credit.getSourceSemester(),
                        credit.getTargetSemester(),
                        entry.remainingAmount());
            }
        }
    }

    private record CreditAllocation(
            List<CreditAllocationEntry> entries,
            BigDecimal appliedAmount,
            BigDecimal remainingAmount) {
    }

    private record CreditAllocationEntry(
            CreditBalance credit,
            BigDecimal appliedAmount,
            BigDecimal remainingAmount) {
    }
}
