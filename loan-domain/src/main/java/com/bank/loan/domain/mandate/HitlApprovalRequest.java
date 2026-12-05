package com.bank.loan.domain.mandate;

import java.math.BigInteger;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Default-deny human-in-the-loop (HITL) approval request bound to exact operation parameters and timeout.
 */
public record HitlApprovalRequest(
        UUID approvalId,
        String mandateId,
        LendToolOperation operation,
        String counterpartyId,
        BigInteger amountMinorUnits,
        String currency,
        Instant requestedAt,
        Instant expiresAt,
        HitlStatus status,
        String decidedBy,
        Instant decidedAt,
        String comment) {

    public HitlApprovalRequest {
        Objects.requireNonNull(approvalId, "approvalId must not be null");
        Objects.requireNonNull(mandateId, "mandateId must not be null");
        Objects.requireNonNull(operation, "operation must not be null");
        Objects.requireNonNull(counterpartyId, "counterpartyId must not be null");
        Objects.requireNonNull(amountMinorUnits, "amountMinorUnits must not be null");
        Objects.requireNonNull(currency, "currency must not be null");
        Objects.requireNonNull(requestedAt, "requestedAt must not be null");
        Objects.requireNonNull(expiresAt, "expiresAt must not be null");
        Objects.requireNonNull(status, "status must not be null");
    }

    public static HitlApprovalRequest pending(
            String mandateId,
            LendToolOperation operation,
            String counterpartyId,
            BigInteger amountMinorUnits,
            String currency,
            Instant requestedAt,
            long timeoutSeconds) {
        return new HitlApprovalRequest(
                UUID.randomUUID(),
                mandateId,
                operation,
                counterpartyId,
                amountMinorUnits,
                currency,
                requestedAt,
                requestedAt.plusSeconds(timeoutSeconds),
                HitlStatus.PENDING,
                null,
                null,
                null);
    }

    public HitlApprovalRequest expireIfTimedOut(Instant now) {
        if (status == HitlStatus.PENDING && now.isAfter(expiresAt)) {
            return new HitlApprovalRequest(
                    approvalId,
                    mandateId,
                    operation,
                    counterpartyId,
                    amountMinorUnits,
                    currency,
                    requestedAt,
                    expiresAt,
                    HitlStatus.EXPIRED,
                    "SYSTEM_DEFAULT_DENY",
                    now,
                    "HITL timeout elapsed; default-deny applied");
        }
        return this;
    }

    public HitlApprovalRequest decide(boolean approved, String actor, String decisionComment, Instant now) {
        if (status == HitlStatus.CONSUMED) {
            throw new MandatePolicyViolationException(
                    "HITL_ALREADY_CONSUMED",
                    "HITL approval already consumed: " + approvalId);
        }
        if (status == HitlStatus.EXPIRED || (status == HitlStatus.PENDING && now.isAfter(expiresAt))) {
            throw new MandatePolicyViolationException(
                    "HITL_APPROVAL_EXPIRED",
                    "HITL approval timed out (default-deny): " + approvalId);
        }
        if (status != HitlStatus.PENDING) {
            throw new IllegalStateException("HITL approval already finalized with status " + status);
        }
        return new HitlApprovalRequest(
                approvalId,
                mandateId,
                operation,
                counterpartyId,
                amountMinorUnits,
                currency,
                requestedAt,
                expiresAt,
                approved ? HitlStatus.APPROVED : HitlStatus.REJECTED,
                actor,
                now,
                decisionComment);
    }

    public HitlApprovalRequest markConsumed(Instant now) {
        if (status == HitlStatus.CONSUMED) {
            throw new MandatePolicyViolationException(
                    "HITL_ALREADY_CONSUMED",
                    "HITL approval already consumed: " + approvalId);
        }
        if (now.isAfter(expiresAt) || status == HitlStatus.EXPIRED) {
            throw new MandatePolicyViolationException(
                    "HITL_APPROVAL_EXPIRED",
                    "HITL approval expired (default-deny): " + approvalId);
        }
        if (status == HitlStatus.REJECTED) {
            throw new MandatePolicyViolationException(
                    "HITL_APPROVAL_REJECTED",
                    "HITL approval was rejected: " + approvalId);
        }
        if (status != HitlStatus.APPROVED) {
            throw new HitlApprovalRequiredException(
                    approvalId,
                    "HITL approval still pending decision: " + approvalId);
        }
        return new HitlApprovalRequest(
                approvalId,
                mandateId,
                operation,
                counterpartyId,
                amountMinorUnits,
                currency,
                requestedAt,
                expiresAt,
                HitlStatus.CONSUMED,
                decidedBy,
                decidedAt,
                comment);
    }

    public void assertUsableFor(
            String targetMandateId,
            LendToolOperation targetOperation,
            String targetCounterpartyId,
            BigInteger targetAmount,
            String targetCurrency,
            Instant now) {
        if (status == HitlStatus.CONSUMED) {
            throw new MandatePolicyViolationException(
                    "HITL_ALREADY_CONSUMED",
                    "HITL approval already consumed: " + approvalId);
        }
        if (now.isAfter(expiresAt) || status == HitlStatus.EXPIRED) {
            throw new MandatePolicyViolationException(
                    "HITL_APPROVAL_EXPIRED",
                    "HITL approval expired (default-deny): " + approvalId);
        }
        if (status == HitlStatus.REJECTED) {
            throw new MandatePolicyViolationException(
                    "HITL_APPROVAL_REJECTED",
                    "HITL approval was rejected: " + approvalId);
        }
        if (status != HitlStatus.APPROVED) {
            throw new HitlApprovalRequiredException(
                    approvalId,
                    "HITL approval still pending decision: " + approvalId);
        }
        if (!mandateId.equals(targetMandateId)
                || operation != targetOperation
                || !counterpartyId.equals(targetCounterpartyId)
                || amountMinorUnits.compareTo(targetAmount) != 0
                || !currency.equals(targetCurrency)) {
            throw new MandatePolicyViolationException(
                    "HITL_BINDING_MISMATCH",
                    "HITL approval parameters do not match requested MCP tool invocation");
        }
    }
}
