package com.kad.jet.audit.service;

import com.kad.jet.audit.model.AuditLog;
import com.kad.jet.audit.repository.AuditLogRepository;
import com.kad.jet.registration.model.Registration;
import com.kad.jet.user.model._User;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class RegistrationAssistanceAuditService {

    private final AuditLogRepository auditLogRepository;

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordAssistedAction(
            _User actor,
            Registration registration,
            String action,
            String assistReason,
            List<UUID> courseIds) {
        Map<String, Object> afterState = new LinkedHashMap<>();
        afterState.put("registrationId", registration.getId());
        afterState.put("studentId", registration.getStudent().getId());
        afterState.put("assistReason", assistReason);
        if (courseIds != null && !courseIds.isEmpty()) {
            afterState.put("courseIds", courseIds);
        }

        auditLogRepository.save(AuditLog.builder()
                .actor(actor)
                .action(action)
                .tableName("registrations")
                .recordId(registration.getId())
                .afterState(afterState)
                .build());
    }
}
