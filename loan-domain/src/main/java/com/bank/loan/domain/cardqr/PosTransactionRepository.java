package com.bank.loan.domain.cardqr;

import java.util.Optional;

public interface PosTransactionRepository {

    PosTransaction save(PosTransaction tx);

    Optional<PosTransaction> findById(String txId);
}
