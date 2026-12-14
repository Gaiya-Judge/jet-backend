package com.kad.jet.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kad.jet.course.controller.CourseController;
import com.kad.jet.course.service.CourseService;
import com.kad.jet.config.controller.SystemConfigController;
import com.kad.jet.config.service.SystemConfigApiService;
import com.kad.jet.security.service.CustomUserDetailsService;
import com.kad.jet.security.service.AuthSessionService;
import com.kad.jet.security.service.AccessTokenRevocationService;
import com.kad.jet.security.service.JwtFilter;
import com.kad.jet.security.service.JwtUtil;
import com.kad.jet.user.model.UserRole;
import com.kad.jet.user.model._User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.context.annotation.Import;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MvcResult;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@WebMvcTest({SystemConfigController.class, CourseController.class})
@Import({SecurityConfig.class, SecurityFilterChainTest.TestBeans.class})
class SecurityFilterChainTest {

    private static final String TEST_JWT_SECRET =
            "security-filter-test-secret-with-at-least-32-bytes";

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @MockitoBean private CustomUserDetailsService customUserDetails;
    @MockitoBean private AccessTokenRevocationService accessTokenRevocationService;
    @MockitoBean private AuthSessionService authSessionService;
    @MockitoBean private SystemConfigApiService systemConfigApiService;
    @MockitoBean private CourseService courseService;

    @TestConfiguration
    static class TestBeans {
        @Bean
        JwtFilter jwtFilter(
                CustomUserDetailsService userDetails,
                AccessTokenRevocationService accessTokenRevocationService,
                AuthSessionService authSessionService,
                ObjectMapper objectMapper) {
            return new JwtFilter(
                    new JwtUtil(), userDetails, accessTokenRevocationService,
                    authSessionService, objectMapper);
        }
    }

    @BeforeEach
    void setUpJwtAndCourseResponses() {
        JwtUtil jwtUtil = new JwtUtil();
        jwtUtil.setSecretKey(TEST_JWT_SECRET);
        jwtUtil.setJwtAccessKeyExpiration(60_000);
        jwtUtil.setJwtRefreshTokenKeyExpiration(120_000);

        when(accessTokenRevocationService.isRevoked(any(UUID.class))).thenReturn(false);
        when(authSessionService.isActive(any(UUID.class), any(UUID.class))).thenReturn(true);
        when(courseService.getActiveCourses(any(Pageable.class))).thenReturn(Page.empty());
        when(courseService.getAllCourses(any(Pageable.class), any(_User.class)))
                .thenReturn(Page.empty());
    }

    @Test
    void protectedRequestWithoutTokenReturns401JetErrorResponse() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/config"))
                .andExpect(status().isUnauthorized())
                .andReturn();

        assertTrue(result.getResponse().getContentType().startsWith("application/json"));
        JsonNode response = objectMapper.readTree(result.getResponse().getContentAsString());
        assertEquals(401, response.get("status").asInt());
        assertEquals("unauthorized", response.get("error").asText());
        assertEquals("authentication required", response.get("message").asText());
        assertEquals("/api/config", response.get("path").asText());
        assertTrue(response.hasNonNull("timestamp"));
    }

    @Test
    void publicAuthenticationEndpointsRemainAccessibleWithoutAuthentication() throws Exception {
        for (String path : new String[]{
                "/api/user/auth/login", "/api/user/auth/refresh-token",
                "/api/user/auth/activate", "/api/user/auth/activation/resend"}) {
            int status = mockMvc.perform(post(path)).andReturn().getResponse().getStatus();
            assertNotEquals(401, status, path + " should remain publicly accessible");
        }
    }

    @Test
    void publicPingAndPaymentWebhookRemainAccessibleWithoutAuthentication() throws Exception {
        assertNotEquals(401, mockMvc.perform(get("/api/ping"))
                .andReturn().getResponse().getStatus());
        assertNotEquals(401, mockMvc.perform(post("/api/payment/webhook"))
                .andReturn().getResponse().getStatus());
    }

    @Test
    void logoutRequiresAuthentication() throws Exception {
        mockMvc.perform(post("/api/user/auth/logout")
                        .contentType("application/json")
                        .content("{\"refreshToken\":\"refresh-token\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void authenticatedHodIsDeniedAnOrdinaryReadEndpoint() throws Exception {
        _User hod = authenticatedUser(UserRole.HOD);

        MvcResult result = mockMvc.perform(get("/api/course")
                        .header("Authorization", bearerToken(hod)))
                .andExpect(status().isForbidden())
                .andReturn();

        JsonNode response = objectMapper.readTree(result.getResponse().getContentAsString());
        assertEquals("access denied", response.get("error").asText());
        assertEquals("you do not have permission to perform this action",
                response.get("message").asText());
        verify(customUserDetails).loadUserByUsername(hod.getEmail());
        verifyNoInteractions(courseService);
    }

    @Test
    void authenticatedHodIsDeniedARoleProtectedAdministrativeEndpoint() throws Exception {
        _User hod = authenticatedUser(UserRole.HOD);

        mockMvc.perform(get("/api/course/all")
                        .header("Authorization", bearerToken(hod)))
                .andExpect(status().isForbidden());

        verify(customUserDetails).loadUserByUsername(hod.getEmail());
        verifyNoInteractions(courseService);
    }

    @Test
    void authenticatedNonHodUsersCanAccessOrdinaryAndAuthorizedAdministrativeEndpoints()
            throws Exception {
        _User student = authenticatedUser(UserRole.STUDENT);
        mockMvc.perform(get("/api/course")
                        .header("Authorization", bearerToken(student)))
                .andExpect(status().isOk());
        verify(courseService).getActiveCourses(any(Pageable.class));

        _User itAdmin = authenticatedUser(UserRole.IT_ADMIN);
        mockMvc.perform(get("/api/course/all")
                        .header("Authorization", bearerToken(itAdmin)))
                .andExpect(status().isOk());
        verify(courseService).getAllCourses(any(Pageable.class), any(_User.class));
    }

    private _User authenticatedUser(UserRole role) {
        _User user = _User.builder()
                .id(UUID.randomUUID())
                .email(role.name().toLowerCase() + "@example.test")
                .fullName("Test " + role.name())
                .password("unused")
                .userRole(role)
                .isActive(true)
                .isBanned(false)
                .build();
        when(customUserDetails.loadUserByUsername(user.getEmail())).thenReturn(user);
        return user;
    }

    private String bearerToken(_User user) {
        return "Bearer " + JwtUtil.generateAccessToken(user, UUID.randomUUID());
    }
}
