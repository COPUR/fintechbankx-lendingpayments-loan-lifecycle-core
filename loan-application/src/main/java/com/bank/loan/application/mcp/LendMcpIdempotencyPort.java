package com.bank.loan.application.mcp;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * 24-hour TTL idempotency port persisting canonical JSON SHA-256 fingerprints and both
 * succeeded and denied/HITL outcomes so retries do not re-execute side effects.
 */
public interface LendMcpIdempotencyPort {

    record StoredOutcome(
            String scopedKey,
            String requestHash,
            Object response,
            boolean failed,
            String failureType,
            String failureCode,
            String failureMessage,
            UUID hitlApprovalId,
            Instant recordedAt,
            Instant expiresAt) {
    }

    Optional<StoredOutcome> findActive(String scopedKey, String requestHash, Instant now);

    void saveSuccess(String scopedKey, String requestHash, Object response, Instant now);

    void saveFailure(
            String scopedKey,
            String requestHash,
            String failureType,
            String failureCode,
            String failureMessage,
            UUID hitlApprovalId,
            Instant now);

    String hashCanonicalObject(Object payload);
}
