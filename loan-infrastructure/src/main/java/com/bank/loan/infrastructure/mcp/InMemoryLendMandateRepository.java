package com.bank.loan.infrastructure.mcp;

import com.bank.loan.domain.mandate.LendAgentMandate;
import com.bank.loan.domain.mandate.LendMandateRepository;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.stereotype.Repository;

/**
 * In-memory repository for family-local LEND agent mandates.
 */
@Repository
public class InMemoryLendMandateRepository implements LendMandateRepository {

    private final ConcurrentMap<String, LendAgentMandate> store = new ConcurrentHashMap<>();

    @Override
    public LendAgentMandate save(LendAgentMandate mandate) {
        store.put(mandate.getMandateId(), mandate);
        return mandate;
    }

    @Override
    public Optional<LendAgentMandate> findById(String mandateId) {
        if (mandateId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(store.get(mandateId.trim()));
    }
}
