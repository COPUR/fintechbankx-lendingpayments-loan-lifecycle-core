package com.bank.loan.application.compliance;

import com.bank.loan.domain.compliance.PreContractDisclosure;

import java.util.Optional;

public interface PreContractDisclosureRepository {

    PreContractDisclosure save(PreContractDisclosure disclosure);

    Optional<PreContractDisclosure> findById(String disclosureId);
}
