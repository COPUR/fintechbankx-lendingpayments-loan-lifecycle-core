package com.bank.loan.application.mcp;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Transactional CloudEvents 1.0 outbox envelope for LEND mandate and MCP events.
 */
public record LendMcpOutboxMessage(
        String ceId,
        String ceType,
        String ceSpecversion,
        String ceSource,
        Instant ceTime,
        String traceparent,
        String mandateId,
        String partitionKey,
        String payloadJson,
        boolean published,
        Instant publishedAt) {

    public static final String CE_SPEC_VERSION = "1.0";
    public static final String CE_SOURCE = "urn:bank:svc-ln-loan-lifecycle:lend-mcp";
    private static final Pattern NON_ZERO_TRACEPARENT = Pattern.compile(
            "^00-(?!0{32})[0-9a-f]{32}-(?!0{16})[0-9a-f]{16}-[0-9a-f]{2}$");
    private static final SecureRandom RANDOM = new SecureRandom();

    public LendMcpOutboxMessage {
        Objects.requireNonNull(ceId, "ceId must not be null");
        Objects.requireNonNull(ceType, "ceType must not be null");
        Objects.requireNonNull(ceSpecversion, "ceSpecversion must not be null");
        Objects.requireNonNull(ceSource, "ceSource must not be null");
        Objects.requireNonNull(ceTime, "ceTime must not be null");
        Objects.requireNonNull(traceparent, "traceparent must not be null");
        Objects.requireNonNull(mandateId, "mandateId must not be null");
        Objects.requireNonNull(partitionKey, "partitionKey must not be null");
        Objects.requireNonNull(payloadJson, "payloadJson must not be null");
    }

    public static LendMcpOutboxMessage pending(
            String ceType,
            String traceparent,
            String mandateId,
            String partitionKey,
            Instant occurredAt,
            String payloadJson) {
        return new LendMcpOutboxMessage(
                UUID.randomUUID().toString(),
                ceType,
                CE_SPEC_VERSION,
                CE_SOURCE,
                occurredAt,
                normalizeTraceparent(traceparent),
                mandateId,
                partitionKey,
                payloadJson,
                false,
                null);
    }

    public LendMcpOutboxMessage markPublished(Instant ackTime) {
        return new LendMcpOutboxMessage(
                ceId,
                ceType,
                ceSpecversion,
                ceSource,
                ceTime,
                traceparent,
                mandateId,
                partitionKey,
                payloadJson,
                true,
                ackTime);
    }

    public static String normalizeTraceparent(String candidate) {
        if (candidate != null && NON_ZERO_TRACEPARENT.matcher(candidate.trim()).matches()) {
            return candidate.trim();
        }
        byte[] traceBytes = new byte[16];
        byte[] spanBytes = new byte[8];
        RANDOM.nextBytes(traceBytes);
        RANDOM.nextBytes(spanBytes);
        traceBytes[0] |= 0x01;
        spanBytes[0] |= 0x01;
        HexFormat hex = HexFormat.of();
        return "00-" + hex.formatHex(traceBytes) + "-" + hex.formatHex(spanBytes) + "-01";
    }
}
