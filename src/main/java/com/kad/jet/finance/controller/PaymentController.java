package com.kad.jet.finance.controller;

import com.kad.jet.finance.dto.*;
import com.kad.jet.finance.service.PaymentService;
import com.kad.jet.user.model._User;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("api/payment")
@RequiredArgsConstructor
public class PaymentController {

    private final PaymentService paymentService;

    @PostMapping("/initiate")
    public ResponseEntity<?> initiatePayment(
            @AuthenticationPrincipal _User currentUser,
            @Valid @RequestBody InitiatePaymentRequest request) {

        InitiatePaymentResponse response =
                paymentService.initiatePayment(currentUser, request);

        return ResponseEntity.status(HttpStatus.CREATED)
                .body(response);
    }

    @PostMapping("/webhook")
    public ResponseEntity<?> handleWebhook(
            @RequestHeader("x-paystack-signature")
            String paystackSignature,
            @RequestBody String rawPayload) {

        paymentService.handleWebhook(paystackSignature, rawPayload);
        return ResponseEntity.ok().build();
    }

    @PostMapping("/verify-status/{reference}")
    public ResponseEntity<?> verifyPaymentStatus(
            @AuthenticationPrincipal _User currentUser,
            @PathVariable String reference) {

        PaymentResponse response =
                paymentService.verifyPaymentStatus(
                        currentUser, reference);

        return ResponseEntity.ok(response);
    }

    @GetMapping("/tuition-account/{tuitionAccountId}")
    public ResponseEntity<?> getTuitionAccount(
            @AuthenticationPrincipal _User currentUser,
            @PathVariable UUID tuitionAccountId) {

        TuitionAccountResponse response =
                paymentService.getTuitionAccount(
                        currentUser, tuitionAccountId);

        return ResponseEntity.ok(response);
    }
}
