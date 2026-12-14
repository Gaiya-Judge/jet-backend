package com.kad.jet.security;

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

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(
        controllers = PaymentController.class,
        properties = {
                "springdoc.api-docs.enabled=false",
                "springdoc.swagger-ui.enabled=false"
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
class OpenApiDisabledTest {

    @Autowired private MockMvc mockMvc;

    @MockitoBean private PaymentService paymentService;
    @MockitoBean private CustomUserDetailsService customUserDetails;
    @MockitoBean private AccessTokenRevocationService accessTokenRevocationService;
    @MockitoBean private AuthSessionService authSessionService;

    @Test
    void apiDocsAreNotServedWhenDisabled() throws Exception {
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isNotFound());
    }
}
