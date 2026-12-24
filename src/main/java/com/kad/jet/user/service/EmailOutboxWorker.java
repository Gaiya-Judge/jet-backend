package com.kad.jet.user.service;

import com.kad.jet.logging.ActionEventLogger;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class EmailOutboxWorker {

    private final EmailOutboxClaimService claimService;
    private final EmailOutboxDeliveryService deliveryService;

    @Value("${activation.outbox.batch-size:20}")
    private int batchSize;

    @Scheduled(fixedDelayString = "${activation.outbox.poll-interval-ms:5000}")
    public void processPendingMessages() {
        for (var messageId : claimService.claimBatch(batchSize)) {
            try {
                deliveryService.deliver(messageId);
            } catch (RuntimeException e) {
                ActionEventLogger.emailProcessingError(messageId, e);
            }
        }
    }
}
