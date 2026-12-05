package com.bank.loan.domain.mandate;

import java.util.UUID;

/**
 * Raised when an operation requires explicit human-in-the-loop (HITL) approval before execution.
 */
public class HitlApprovalRequiredException extends RuntimeException {

    private final UUID approvalId;

    public HitlApprovalRequiredException(UUID approvalId, String message) {
        super(message);
        this.approvalId = approvalId;
    }

    public UUID getApprovalId() {
        return approvalId;
    }
}
