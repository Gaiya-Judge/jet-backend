package com.kad.jet.department.service;

import com.kad.jet.department.dto.CreateDepartmentRequest;
import com.kad.jet.department.dto.UpdateDepartmentRequest;
import com.kad.jet.department.controller.DepartmentController;
import com.kad.jet.department.mapper.DepartmentMapper;
import com.kad.jet.department.model.Department;
import com.kad.jet.department.repository.DepartmentRepository;
import com.kad.jet.notification.event.DepartmentCreatedEvent;
import com.kad.jet.program.model.Program;
import com.kad.jet.program.repository.ProgramRepository;
import com.kad.jet.user.model.UserRole;
import com.kad.jet.user.model._User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class DepartmentServiceImpTest {

    @Mock private DepartmentRepository departmentRepository;
    @Mock private ProgramRepository programRepository;
    @Mock private ApplicationEventPublisher eventPublisher;

    private DepartmentServiceImp service;

    @BeforeEach
    void setUp() {
        service = new DepartmentServiceImp(
                departmentRepository,
                programRepository,
                eventPublisher);
    }

    @Test
    void createDepartmentCreatesActiveDepartmentAndPublishesEvent() {
        _User admin = adminUser();
        UUID programId = UUID.randomUUID();
        Program program = Program.builder().id(programId).name("Engineering").build();
        CreateDepartmentRequest request = new CreateDepartmentRequest("Computer Engineering", programId);
        when(programRepository.findById(programId)).thenReturn(Optional.of(program));
        when(departmentRepository.save(any(Department.class))).thenAnswer(invocation -> invocation.getArgument(0));

        var response = service.createDepartment(admin, request);

        ArgumentCaptor<Department> departmentCaptor = ArgumentCaptor.forClass(Department.class);
        verify(departmentRepository).save(departmentCaptor.capture());
        Department savedDepartment = departmentCaptor.getValue();
        assertTrue(savedDepartment.getIsActive());
        assertNull(savedDepartment.getHod());
        assertTrue(response.getIs_active());
        verify(eventPublisher).publishEvent(any(DepartmentCreatedEvent.class));
    }

    @Test
    void createDepartmentRejectsInvalidProgram() {
        _User admin = adminUser();
        UUID programId = UUID.randomUUID();
        when(programRepository.findById(programId)).thenReturn(Optional.empty());

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.createDepartment(admin, new CreateDepartmentRequest("Engineering", programId)));

        assertEquals(HttpStatus.NOT_FOUND, exception.getStatusCode());
        verifyNoInteractions(departmentRepository, eventPublisher);
    }

    @Test
    void createDepartmentRejectsDuplicateName() {
        _User admin = adminUser();
        UUID programId = UUID.randomUUID();
        Program program = Program.builder().id(programId).name("Engineering").build();
        when(programRepository.findById(programId)).thenReturn(Optional.of(program));
        when(departmentRepository.existsByNameIgnoreCase("Engineering")).thenReturn(true);

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.createDepartment(admin,
                        new CreateDepartmentRequest("Engineering", programId)));

        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatusCode());
        verify(departmentRepository, never()).save(any(Department.class));
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void departmentResponsesHideStoredHodAssignments() throws Exception {
        _User hod = _User.builder()
                .id(UUID.randomUUID())
                .fullName("Legacy HOD")
                .userRole(UserRole.HOD)
                .build();
        Department department = Department.builder()
                .id(UUID.randomUUID())
                .name("Computer Engineering")
                .hod(hod)
                .program(Program.builder().id(UUID.randomUUID()).name("Engineering").build())
                .isActive(true)
                .build();

        String responseJson = new ObjectMapper()
                .writeValueAsString(DepartmentMapper.toDto(department));

        assertFalse(responseJson.contains("hod_id"));
        assertFalse(responseJson.contains("hodName"));
        assertSame(hod, department.getHod());
    }

    @Test
    void normalDepartmentUpdatesAndActivationPreserveStoredHodReference() {
        _User hod = _User.builder()
                .id(UUID.randomUUID())
                .userRole(UserRole.HOD)
                .build();
        UUID departmentId = UUID.randomUUID();
        Department department = Department.builder()
                .id(departmentId)
                .name("Computer Engineering")
                .hod(hod)
                .program(Program.builder().id(UUID.randomUUID()).name("Engineering").build())
                .isActive(true)
                .build();
        when(departmentRepository.findById(departmentId)).thenReturn(Optional.of(department));
        when(departmentRepository.save(any(Department.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        service.updateDepartment(
                adminUser(), departmentId, new UpdateDepartmentRequest("Engineering", null));
        service.softDeleteDepartment(adminUser(), departmentId);
        assertFalse(department.getIsActive());
        service.restoreSoftDeletedDepartment(adminUser(), departmentId);

        assertEquals("Engineering", department.getName());
        assertTrue(department.getIsActive());
        assertSame(hod, department.getHod());
        verify(departmentRepository, times(3)).save(department);
    }

    @Test
    void departmentHodAssignmentEndpointIsNoLongerMapped() throws Exception {
        MockMvc mockMvc = MockMvcBuilders
                .standaloneSetup(new DepartmentController(service))
                .build();

        mockMvc.perform(put("/api/department/{id}/hod", UUID.randomUUID()))
                .andExpect(status().isNotFound());
    }

    @Test
    void departmentRestoreEndpointIsMappedAndUsesExistingAuthorization() throws Exception {
        MockMvc mockMvc = MockMvcBuilders
                .standaloneSetup(new DepartmentController(service))
                .build();

        mockMvc.perform(put("/api/department/{id}/restore", UUID.randomUUID()))
                .andExpect(status().isForbidden());
    }

    @Test
    void departmentRestoreRejectsHod() {
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(
                ResponseStatusException.class,
                () -> service.restoreSoftDeletedDepartment(
                        _User.builder().userRole(UserRole.HOD).build(),
                        UUID.randomUUID())).getStatusCode());
        verifyNoInteractions(departmentRepository);
    }

    private _User adminUser() {
        return _User.builder().id(UUID.randomUUID()).userRole(UserRole.IT_ADMIN).build();
    }
}