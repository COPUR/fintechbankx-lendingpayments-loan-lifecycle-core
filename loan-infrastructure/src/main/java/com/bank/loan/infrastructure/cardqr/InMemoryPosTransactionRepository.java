package com.bank.loan.infrastructure.cardqr;

import com.bank.loan.domain.cardqr.PosTransaction;
import com.bank.loan.domain.cardqr.PosTransactionRepository;
import org.springframework.stereotype.Repository;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Repository
public class InMemoryPosTransactionRepository implements PosTransactionRepository {

    private final Map<String, PosTransaction> store = new ConcurrentHashMap<>();

    @Override
    public PosTransaction save(PosTransaction tx) {
        store.put(tx.getTxId(), tx);
        return tx;
    }

    @Override
    public Optional<PosTransaction> findById(String txId) {
        return Optional.ofNullable(store.get(txId));
    }
}
