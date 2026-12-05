package com.bank.loan.domain.mandate;

import java.util.Optional;
import java.util.UUID;
import java.util.function.UnaryOperator;

/**
 * Persistence port for default-deny HITL approval requests.
 */
public interface HitlApprovalRepository {

    HitlApprovalRequest save(HitlApprovalRequest request);

    Optional<HitlApprovalRequest> findById(UUID approvalId);

    default Optional<HitlApprovalRequest> updateAtomically(
            UUID approvalId,
            UnaryOperator<HitlApprovalRequest> updater) {
        Optional<HitlApprovalRequest> current = findById(approvalId);
        if (current.isEmpty()) {
            return Optional.empty();
        }
        HitlApprovalRequest updated = updater.apply(current.get());
        return Optional.of(save(updated));
    }
}
