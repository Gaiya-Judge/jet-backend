package com.kad.jet.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kad.jet.config.OpenApiConfig;
import com.kad.jet.finance.controller.PaymentController;
import com.kad.jet.finance.service.PaymentService;
import com.kad.jet.security.service.AccessTokenRevocationService;
import com.kad.jet.security.service.AuthSessionService;
import com.kad.jet.security.service.CustomUserDetailsService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springdoc.core.configuration.SpringDocConfiguration;
import org.springdoc.core.properties.SpringDocConfigProperties;
import org.springdoc.core.properties.SwaggerUiConfigProperties;
import org.springdoc.core.properties.SwaggerUiOAuthProperties;
import org.springdoc.webmvc.core.configuration.MultipleOpenApiSupportConfiguration;
import org.springdoc.webmvc.core.configuration.SpringDocWebMvcConfiguration;
import org.springdoc.webmvc.ui.SwaggerConfig;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(
        controllers = PaymentController.class,
        properties = {
                "springdoc.api-docs.enabled=true",
                "springdoc.swagger-ui.enabled=true"
        })
@Import({SecurityConfig.class, OpenApiConfig.class, SecurityFilterChainTest.TestBeans.class})
@ImportAutoConfiguration({
        SpringDocConfiguration.class,
        SpringDocConfigProperties.class,
        SpringDocWebMvcConfiguration.class,
        MultipleOpenApiSupportConfiguration.class,
        SwaggerConfig.class,
        SwaggerUiConfigProperties.class,
        SwaggerUiOAuthProperties.class
})
class OpenApiEnabledTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;

    @MockitoBean private PaymentService paymentService;
    @MockitoBean private CustomUserDetailsService customUserDetails;
    @MockitoBean private AccessTokenRevocationService accessTokenRevocationService;
    @MockitoBean private AuthSessionService authSessionService;

    @Test
    void apiDocsArePublicAndContainGlobalBearerSchemeButNoRemovedBankTransferRoutes()
            throws Exception {
        String response = mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        JsonNode docs = objectMapper.readTree(response);

        assertEquals("JET API", docs.path("info").path("title").asText());
        assertTrue(docs.path("components").path("securitySchemes").has("bearerAuth"));
        assertTrue(docs.path("security").toString().contains("bearerAuth"));

        JsonNode paths = docs.path("paths");
        assertFalse(paths.has("/api/payment/bank-transfer"));
        assertFalse(paths.has("/api/payment/{id}/verify"));
        assertFalse(paths.has("/api/payment/{id}/reject"));
        assertFalse(paths.has("/api/payment/pending-verification"));
    }

    @Test
    void protectedApiRouteStillRequiresAuthentication() throws Exception {
        mockMvc.perform(get("/api/payment/tuition-account/00000000-0000-0000-0000-000000000001"))
                .andExpect(status().isUnauthorized());
    }
}
