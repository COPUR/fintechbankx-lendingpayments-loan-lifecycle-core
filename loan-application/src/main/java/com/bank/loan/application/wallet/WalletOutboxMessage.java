package com.bank.loan.application.wallet;

import java.time.Instant;
import java.util.Objects;

public record WalletOutboxMessage(
        String ceId,
        String ceType,
        String ceSource,
        Instant ceTime,
        String traceparent,
        String mandateId,
        String partitionKey,
        String payloadJson
) {

    public WalletOutboxMessage {
        Objects.requireNonNull(ceId, "ceId must not be null");
        Objects.requireNonNull(ceType, "ceType must not be null");
        Objects.requireNonNull(ceSource, "ceSource must not be null");
        Objects.requireNonNull(ceTime, "ceTime must not be null");
        Objects.requireNonNull(partitionKey, "partitionKey must not be null");
        Objects.requireNonNull(payloadJson, "payloadJson must not be null");
    }
}
