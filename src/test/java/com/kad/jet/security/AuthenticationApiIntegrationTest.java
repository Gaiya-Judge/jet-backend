package com.kad.jet.security;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class AuthenticationApiIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void loginApiEndpointFailsWith401OnBadCredentials() throws Exception {
        String invalidPayload = """
                {
                    "identifier": "unknown.user@etsjkb.edu.ng",
                    "password": "WrongPassword123!"
                }
                """;

        mockMvc.perform(post("/api/user/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invalidPayload))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.error").value("bad credential"));
    }

    @Test
    void loginApiEndpointFailsWith400OnValidationFailure() throws Exception {
        String missingIdentifierPayload = """
                {
                    "identifier": "",
                    "password": "Password123"
                }
                """;

        mockMvc.perform(post("/api/user/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(missingIdentifierPayload))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value(containsString(
                        "Identifier (email or matric number) is required")));
    }

    @Test
    void loginApiEndpointSucceedsWithValidCredentials() throws Exception {
        String validPayload = """
                {
                    "identifier": "admin@jet.com",
                    "password": "admin123"
                }
                """;

        mockMvc.perform(post("/api/user/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").isString())
                .andExpect(jsonPath("$.refreshToken").isString())
                .andExpect(jsonPath("$.email").value("admin@jet.com"))
                .andExpect(jsonPath("$.role").value("SUPER_ADMIN"))
                .andExpect(jsonPath("$.userId", notNullValue()));
    }
}
