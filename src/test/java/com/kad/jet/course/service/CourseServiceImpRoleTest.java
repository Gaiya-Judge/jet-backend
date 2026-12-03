package com.kad.jet.course.service;

import com.kad.jet.course.dto.CreateCourseRequest;
import com.kad.jet.course.dto.UpdateCourseRequest;
import com.kad.jet.course.model.Course;
import com.kad.jet.course.model.CourseType;
import com.kad.jet.course.repository.CourseRepository;
import com.kad.jet.department.model.Department;
import com.kad.jet.department.repository.DepartmentRepository;
import com.kad.jet.semester.model.SemesterType;
import com.kad.jet.user.model.UserRole;
import com.kad.jet.user.model._User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CourseServiceImpRoleTest {

    @Mock private CourseRepository courseRepository;
    @Mock private DepartmentRepository departmentRepository;
    @Mock private ApplicationEventPublisher eventPublisher;

    private CourseServiceImp service;
    private final UUID departmentId = UUID.randomUUID();
    private final UUID courseId = UUID.randomUUID();
    private final Department department = Department.builder()
            .id(departmentId)
            .name("Engineering")
            .build();

    @BeforeEach
    void setUp() {
        service = new CourseServiceImp(courseRepository, departmentRepository, eventPublisher);
    }

    @Test
    void deanItAdminAndSuperAdminCanPerformAllCourseAdministration() {
        when(departmentRepository.findById(departmentId)).thenReturn(Optional.of(department));
        when(courseRepository.save(any(Course.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(courseRepository.findById(courseId)).thenReturn(Optional.of(course()));
        when(courseRepository.findAll(any(PageRequest.class))).thenReturn(Page.empty());

        for (UserRole role : new UserRole[]{
                UserRole.DEAN, UserRole.IT_ADMIN, UserRole.SUPER_ADMIN}) {
            _User user = user(role);
            service.createCourse(createRequest(), user);
            service.updateCourse(courseId, new UpdateCourseRequest(), user);
            service.deleteCourse(courseId, user);
            service.getAllCourses(PageRequest.of(0, 10), user);
        }

        verify(courseRepository, times(9)).save(any(Course.class));
        verify(courseRepository, times(6)).findById(courseId);
        verify(eventPublisher, times(3)).publishEvent(any(Object.class));
    }

    @Test
    void registrarAndHodCannotAdministerCourses() {
        for (UserRole role : new UserRole[]{UserRole.REGISTRAR, UserRole.HOD}) {
            _User user = user(role);
            assertEquals(HttpStatus.FORBIDDEN, assertThrows(
                    ResponseStatusException.class,
                    () -> service.createCourse(createRequest(), user)).getStatusCode());
            assertEquals(HttpStatus.FORBIDDEN, assertThrows(
                    ResponseStatusException.class,
                    () -> service.updateCourse(courseId, new UpdateCourseRequest(), user)).getStatusCode());
            assertEquals(HttpStatus.FORBIDDEN, assertThrows(
                    ResponseStatusException.class,
                    () -> service.deleteCourse(courseId, user)).getStatusCode());
            assertEquals(HttpStatus.FORBIDDEN, assertThrows(
                    ResponseStatusException.class,
                    () -> service.getAllCourses(PageRequest.of(0, 10), user)).getStatusCode());
        }

        verifyNoInteractions(courseRepository, departmentRepository, eventPublisher);
    }

    private Course course() {
        return Course.builder()
                .id(courseId)
                .courseCode("ENG101")
                .title("Engineering")
                .creditUnits(3)
                .courseType(CourseType.COMPULSORY)
                .semesterType(SemesterType.FIRST)
                .level(100)
                .isActive(true)
                .department(department)
                .build();
    }

    private CreateCourseRequest createRequest() {
        CreateCourseRequest request = new CreateCourseRequest();
        request.setCourseCode("ENG101");
        request.setTitle("Engineering");
        request.setCreditUnits(3);
        request.setCourseType(CourseType.COMPULSORY);
        request.setSemesterType(SemesterType.FIRST);
        request.setDepartmentId(departmentId);
        request.setLevel(100);
        request.setIsDepartmentRestricted(false);
        return request;
    }

    private _User user(UserRole role) {
        return _User.builder().id(UUID.randomUUID()).userRole(role).build();
    }
}
