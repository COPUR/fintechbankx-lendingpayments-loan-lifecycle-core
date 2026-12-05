package com.bank.loan.infrastructure.mcp;

import com.bank.loan.domain.mandate.HitlApprovalRepository;
import com.bank.loan.domain.mandate.HitlApprovalRequest;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.UnaryOperator;
import org.springframework.stereotype.Repository;

/**
 * In-memory repository for default-deny HITL approval requests.
 */
@Repository
public class InMemoryHitlApprovalRepository implements HitlApprovalRepository {

    private final ConcurrentMap<UUID, HitlApprovalRequest> store = new ConcurrentHashMap<>();

    @Override
    public HitlApprovalRequest save(HitlApprovalRequest request) {
        store.put(request.approvalId(), request);
        return request;
    }

    @Override
    public Optional<HitlApprovalRequest> findById(UUID approvalId) {
        return Optional.ofNullable(store.get(approvalId));
    }

    @Override
    public Optional<HitlApprovalRequest> updateAtomically(
            UUID approvalId,
            UnaryOperator<HitlApprovalRequest> updater) {
        return Optional.ofNullable(store.computeIfPresent(approvalId, (ignored, current) -> updater.apply(current)));
    }
}
