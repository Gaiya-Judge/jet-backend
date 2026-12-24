package com.kad.jet.user.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.List;
import java.util.Map;

@Service
public class ActivationEmailSender {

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
            restTemplate.exchange(apiUrl, HttpMethod.POST, request, Void.class);
        } catch (HttpStatusCodeException e) {
            int status = e.getStatusCode().value();
            if (status == 401 || status == 403 || status == 429) {
                throw new EmailDeliveryException(false, "BREVO_REJECTED_RETRYABLE");
            }
            if (status >= 400 && status < 500) {
                throw new EmailDeliveryException(true, "BREVO_PERMANENT_FAILURE");
            }
            throw new EmailDeliveryException(false, "BREVO_TEMPORARY_FAILURE");
        } catch (RestClientException e) {
            throw new EmailDeliveryException(false, "BREVO_TEMPORARY_FAILURE");
        }
    }

    private static RestTemplate createRestTemplate() {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(10_000);
        requestFactory.setReadTimeout(10_000);
        return new RestTemplate(requestFactory);
    }
}
