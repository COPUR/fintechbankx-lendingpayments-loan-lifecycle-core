package com.bank.loan.domain.mandate;

import java.util.Optional;

/**
 * Persistence port for family-local LEND agent mandates.
 */
public interface LendMandateRepository {

    LendAgentMandate save(LendAgentMandate mandate);

    Optional<LendAgentMandate> findById(String mandateId);
}
