package com.kad.jet.user.service;

import com.kad.jet.logging.SafeLog;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class ActivationEmailSender {

    private static final Logger LOGGER = LoggerFactory.getLogger(ActivationEmailSender.class);
    private static final Pattern BREVO_ERROR_CODE =
            Pattern.compile("\"code\"\\s*:\\s*\"([a-z_]+)\"");
    private final RestTemplate restTemplate = createRestTemplate();

    @Value("${activation.email.brevo.api-key:}")
    private String apiKey;

    @Value("${activation.email.brevo.api-url:https://api.brevo.com/v3/smtp/email}")
    private String apiUrl;

    @Value("${activation.email.from:}")
    private String fromAddress;

    @Value("${activation.email.sender-name:JET}")
    private String senderName;

    @Value("${activation.frontend-base-url:}")
    private String frontendBaseUrl;

    public void sendActivationEmail(String recipient, String rawToken) {
        if (apiKey == null || apiKey.isBlank()
                || fromAddress == null || fromAddress.isBlank()
                || frontendBaseUrl == null || frontendBaseUrl.isBlank()) {
            throw new EmailDeliveryException(true, "EMAIL_CONFIGURATION_MISSING");
        }

        String baseUrl = frontendBaseUrl.endsWith("/")
                ? frontendBaseUrl.substring(0, frontendBaseUrl.length() - 1)
                : frontendBaseUrl;
        String activationLink = UriComponentsBuilder.fromUriString(baseUrl)
                .path("/activate")
                .queryParam("token", rawToken)
                .build()
                .encode()
                .toUriString();

        String text = "Your JET account is ready. Create your password and activate it using this link:\n\n"
                + activationLink + "\n\nThis link expires after the configured activation period " +
                "and can only be used once.";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("api-key", apiKey);
        HttpEntity<Map<String, Object>> request = new HttpEntity<>(Map.of(
                "sender", Map.of("name", senderName, "email", fromAddress),
                "to", List.of(Map.of("email", recipient)),
                "subject", "Activate your JET account",
                "textContent", text), headers);

        try {
            var response = restTemplate.exchange(apiUrl, HttpMethod.POST, request, Void.class);
            LOGGER.info("Brevo HTTP response status={}", response.getStatusCode().value());
        } catch (HttpStatusCodeException e) {
            int status = e.getStatusCode().value();
            String errorCode = brevoErrorCode(e.getResponseBodyAsString());
            if (errorCode == null) {
                LOGGER.warn("Brevo HTTP response status={}", status);
            } else {
                LOGGER.warn("Brevo HTTP response status={} code={}", status, errorCode);
            }
            if (status == 401 || status == 403 || status == 429) {
                throw new EmailDeliveryException(false, "BREVO_REJECTED_RETRYABLE");
            }
            if (status >= 400 && status < 500) {
                throw new EmailDeliveryException(true, "BREVO_PERMANENT_FAILURE");
            }
            throw new EmailDeliveryException(false, "BREVO_TEMPORARY_FAILURE");
        } catch (RestClientException e) {
            LOGGER.warn("Brevo network error exceptionClass={}",
                    e.getClass().getName(), SafeLog.sanitize(e));
            throw new EmailDeliveryException(false, "BREVO_TEMPORARY_FAILURE");
        }
    }

    private String brevoErrorCode(String responseBody) {
        Matcher matcher = BREVO_ERROR_CODE.matcher(responseBody);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static RestTemplate createRestTemplate() {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(10_000);
        requestFactory.setReadTimeout(10_000);
        return new RestTemplate(requestFactory);
    }
}
