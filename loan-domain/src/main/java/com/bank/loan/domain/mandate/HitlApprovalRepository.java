package com.bank.loan.domain.mandate;

import java.util.Optional;
import java.util.UUID;

/**
 * Persistence port for default-deny HITL approval requests.
 */
public interface HitlApprovalRepository {

    HitlApprovalRequest save(HitlApprovalRequest request);

    Optional<HitlApprovalRequest> findById(UUID approvalId);
}
