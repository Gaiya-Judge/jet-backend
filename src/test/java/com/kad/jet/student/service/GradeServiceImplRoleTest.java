package com.kad.jet.student.service;

import com.kad.jet.course.repository.CourseRepository;
import com.kad.jet.semester.repository.SemesterRepository;
import com.kad.jet.student.model.GradeImportLog;
import com.kad.jet.student.model.StudentProfile;
import com.kad.jet.student.repository.GradeImportLogRepository;
import com.kad.jet.student.repository.StudentGradeRepository;
import com.kad.jet.student.repository.StudentProfileRepository;
import com.kad.jet.user.model.UserRole;
import com.kad.jet.user.model._User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class GradeServiceImplRoleTest {

    @Mock private StudentGradeRepository studentGradeRepository;
    @Mock private StudentProfileRepository studentProfileRepository;
    @Mock private CourseRepository courseRepository;
    @Mock private SemesterRepository semesterRepository;
    @Mock private GradeImportLogRepository gradeImportLogRepository;
    @Mock private ApplicationEventPublisher eventPublisher;

    private GradeServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new GradeServiceImpl(
                studentGradeRepository,
                studentProfileRepository,
                courseRepository,
                semesterRepository,
                gradeImportLogRepository,
                eventPublisher);
    }

    @Test
    void deanItAdminRegistrarAndSuperAdminCanImportGradesAndReadResultsAndLogs() {
        UUID studentId = UUID.randomUUID();
        StudentProfile profile = StudentProfile.builder()
                .id(studentId)
                .user(_User.builder().id(studentId).fullName("Student").build())
                .matricNumber("MAT-001")
                .build();
        when(gradeImportLogRepository.save(any(GradeImportLog.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(studentProfileRepository.findById(studentId)).thenReturn(Optional.of(profile));
        when(gradeImportLogRepository.findAll(any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(Page.empty());
        when(gradeImportLogRepository.findById(any(UUID.class)))
                .thenReturn(Optional.of(GradeImportLog.builder().build()));

        for (UserRole role : new UserRole[]{
                UserRole.DEAN, UserRole.IT_ADMIN, UserRole.REGISTRAR, UserRole.SUPER_ADMIN}) {
            _User staff = user(role);
            service.importGrades(staff, headerOnlyCsv());
            assertTrue(service.getStudentGrades(staff, studentId).isEmpty());
            assertTrue(service.getGradesByAcademicYear(staff, studentId, "2025/2026")
                    .getSemesters().isEmpty());
            assertTrue(service.getGradesByYearAndSemester(
                    staff, studentId, "2025/2026", "FIRST").isEmpty());
            service.getImportLogs(staff, Page.empty().getPageable());
            assertNotNull(service.getImportLogById(staff, UUID.randomUUID()));
        }

        verify(eventPublisher, times(4)).publishEvent(any(Object.class));
    }

    @Test
    void studentsCanReadTheirOwnResultsButNotAnotherStudentsResults() {
        UUID ownId = UUID.randomUUID();
        _User student = user(UserRole.STUDENT, ownId);
        StudentProfile profile = StudentProfile.builder()
                .id(ownId)
                .user(student)
                .matricNumber("MAT-001")
                .build();
        when(studentProfileRepository.findById(ownId)).thenReturn(Optional.of(profile));

        assertTrue(service.getStudentGrades(student, ownId).isEmpty());
        assertTrue(service.getGradesByAcademicYear(student, ownId, "2025/2026")
                .getSemesters().isEmpty());
        assertTrue(service.getGradesByYearAndSemester(student, ownId, "2025/2026", "FIRST").isEmpty());
        assertForbidden(() -> service.importGrades(student, headerOnlyCsv()));
        assertForbidden(() -> service.getImportLogs(student, Page.empty().getPageable()));
        assertForbidden(() -> service.getImportLogById(student, UUID.randomUUID()));

        UUID otherId = UUID.randomUUID();
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(
                ResponseStatusException.class,
                () -> service.getStudentGrades(student, otherId)).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(
                ResponseStatusException.class,
                () -> service.getGradesByAcademicYear(student, otherId, "2025/2026")).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(
                ResponseStatusException.class,
                () -> service.getGradesByYearAndSemester(
                        student, otherId, "2025/2026", "FIRST")).getStatusCode());
    }

    @Test
    void hodAndOtherUnauthorizedRolesCannotImportOrReadResultsOrLogs() {
        for (UserRole role : new UserRole[]{UserRole.HOD, UserRole.BURSAR, UserRole.ACCOUNTANT}) {
            _User user = user(role);
            assertForbidden(() -> service.importGrades(user, headerOnlyCsv()));
            assertForbidden(() -> service.getStudentGrades(user, UUID.randomUUID()));
            assertForbidden(() -> service.getGradesByAcademicYear(
                    user, UUID.randomUUID(), "2025/2026"));
            assertForbidden(() -> service.getGradesByYearAndSemester(
                    user, UUID.randomUUID(), "2025/2026", "FIRST"));
            assertForbidden(() -> service.getImportLogs(user, Page.empty().getPageable()));
            assertForbidden(() -> service.getImportLogById(user, UUID.randomUUID()));
        }

        verifyNoInteractions(
                studentGradeRepository, studentProfileRepository, courseRepository,
                semesterRepository, gradeImportLogRepository, eventPublisher);
    }

    private void assertForbidden(Runnable action) {
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(
                ResponseStatusException.class, action::run).getStatusCode());
    }

    private MockMultipartFile headerOnlyCsv() {
        return new MockMultipartFile(
                "file",
                "grades.csv",
                "text/csv",
                "matric_number,course_code,academic_year,semester_type,grade\n"
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private _User user(UserRole role) {
        return user(role, UUID.randomUUID());
    }

    private _User user(UserRole role, UUID id) {
        return _User.builder().id(id).userRole(role).build();
    }
}
