package com.bank.loan.infrastructure.compliance;

import com.bank.loan.application.compliance.PreContractDisclosureRepository;
import com.bank.loan.domain.compliance.PreContractDisclosure;
import org.springframework.stereotype.Repository;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Repository
public class InMemoryPreContractDisclosureRepository implements PreContractDisclosureRepository {

    private final Map<String, PreContractDisclosure> store = new ConcurrentHashMap<>();

    @Override
    public PreContractDisclosure save(PreContractDisclosure disclosure) {
        store.put(disclosure.disclosureId(), disclosure);
        return disclosure;
    }

    @Override
    public Optional<PreContractDisclosure> findById(String disclosureId) {
        return Optional.ofNullable(store.get(disclosureId));
    }
}
