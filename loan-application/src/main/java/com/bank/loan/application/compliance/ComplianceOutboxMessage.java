package com.bank.loan.application.compliance;

import java.time.Instant;

public record ComplianceOutboxMessage(
        String ceId,
        String ceType,
        String ceSource,
        Instant ceTime,
        String ceSubject,
        String traceparent,
        String mandateId,
        String dataclass,
        String tenantId,
        String partitionKey,
        String payloadJson
) {
}
