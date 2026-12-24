package com.kad.jet.user.service;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

import org.springframework.http.HttpStatus;

class ActivationEmailSenderTest {

    private static final String API_URL = "https://api.brevo.com/v3/smtp/email";
    private static final String API_KEY = "test-api-key";

    @Test
    void sendsBrevoRequestWithConfiguredRecipientAndActivationLink() {
        ActivationEmailSender sender = sender(API_KEY);
        MockRestServiceServer server = server(sender);
        server.expect(requestTo(API_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("api-key", API_KEY))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.sender.name").value("JET Test"))
                .andExpect(jsonPath("$.sender.email").value("no-reply@example.test"))
                .andExpect(jsonPath("$.to[0].email").value("user@example.test"))
                .andExpect(jsonPath("$.subject").value("Activate your JET account"))
                .andExpect(jsonPath("$.textContent").value(org.hamcrest.Matchers.containsString(
                        "https://frontend.example.test/activate?token=test-activation-token")))
                .andRespond(withStatus(HttpStatus.OK));

        sender.sendActivationEmail("user@example.test", "test-activation-token");

        server.verify();
    }

    @Test
    void missingRequiredConfigurationIsPermanentAndDoesNotSendRequest() {
        for (String property : new String[]{"apiKey", "fromAddress", "frontendBaseUrl"}) {
            ActivationEmailSender sender = sender(API_KEY);
            ReflectionTestUtils.setField(sender, property, "");
            MockRestServiceServer server = server(sender);

            EmailDeliveryException exception = assertThrows(EmailDeliveryException.class,
                    () -> sender.sendActivationEmail("user@example.test", "test-activation-token"));

            assertTrue(exception.isPermanent());
            assertEquals("EMAIL_CONFIGURATION_MISSING", exception.getErrorCode());
            server.verify();
        }
    }

    @Test
    void badRequestIsPermanentWithoutExposingBrevoResponse() {
        assertFailure(HttpStatus.BAD_REQUEST, true, "BREVO_PERMANENT_FAILURE");
    }

    @Test
    void unauthorizedResponseIsRetryableWithoutExposingBrevoResponse() {
        assertFailure(HttpStatus.UNAUTHORIZED, false, "BREVO_REJECTED_RETRYABLE");
    }

    @Test
    void serverErrorIsTemporaryWithoutExposingBrevoResponse() {
        assertFailure(HttpStatus.INTERNAL_SERVER_ERROR, false, "BREVO_TEMPORARY_FAILURE");
    }

    @Test
    void logsOnlyBrevoErrorCodeWhenItMatchesAllowedFormat() {
        Logger logger = (Logger) LoggerFactory.getLogger(ActivationEmailSender.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        ActivationEmailSender sender = sender(API_KEY);
        MockRestServiceServer server = server(sender);
        server.expect(requestTo(API_URL))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST)
                        .body("{\"code\":\"invalid_parameter\",\"message\":\"private response\"}"));

        try {
            EmailDeliveryException exception = assertThrows(EmailDeliveryException.class,
                    () -> sender.sendActivationEmail("user@example.test", "test-activation-token"));

            assertEquals("BREVO_PERMANENT_FAILURE", exception.getErrorCode());
            server.verify();
        } finally {
            logger.detachAppender(appender);
        }
        assertEquals(1, appender.list.size());
        String logMessage = appender.list.get(0).getFormattedMessage();
        assertTrue(logMessage.contains("status=400 code=invalid_parameter"));
        assertFalse(logMessage.contains("private response"));
    }

    private static void assertFailure(HttpStatus status, boolean permanent, String errorCode) {
        ActivationEmailSender sender = sender(API_KEY);
        MockRestServiceServer server = server(sender);
        server.expect(requestTo(API_URL))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(status).body("must-not-appear-in-exception"));

        EmailDeliveryException exception = assertThrows(EmailDeliveryException.class,
                () -> sender.sendActivationEmail("user@example.test", "test-activation-token"));

        assertEquals(permanent, exception.isPermanent());
        assertEquals(errorCode, exception.getErrorCode());
        assertFalse(exception.getMessage().contains(API_KEY));
        assertFalse(exception.getMessage().contains("test-activation-token"));
        assertFalse(exception.getMessage().contains("must-not-appear-in-exception"));
        server.verify();
    }

    private static ActivationEmailSender sender(String apiKey) {
        ActivationEmailSender sender = new ActivationEmailSender();
        ReflectionTestUtils.setField(sender, "apiKey", apiKey);
        ReflectionTestUtils.setField(sender, "apiUrl", API_URL);
        ReflectionTestUtils.setField(sender, "fromAddress", "no-reply@example.test");
        ReflectionTestUtils.setField(sender, "senderName", "JET Test");
        ReflectionTestUtils.setField(sender, "frontendBaseUrl", "https://frontend.example.test");
        return sender;
    }

    private static MockRestServiceServer server(ActivationEmailSender sender) {
        RestTemplate restTemplate = (RestTemplate) ReflectionTestUtils.getField(sender, "restTemplate");
        return MockRestServiceServer.bindTo(restTemplate).build();
    }
}
