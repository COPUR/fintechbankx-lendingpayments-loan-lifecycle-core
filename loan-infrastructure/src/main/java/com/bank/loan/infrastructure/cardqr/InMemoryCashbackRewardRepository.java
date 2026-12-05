package com.bank.loan.infrastructure.cardqr;

import com.bank.loan.domain.cardqr.CashbackGrant;
import com.bank.loan.domain.cardqr.CashbackRewardRepository;
import org.springframework.stereotype.Repository;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Repository
public class InMemoryCashbackRewardRepository implements CashbackRewardRepository {

    private final Map<String, CashbackGrant> store = new ConcurrentHashMap<>();

    @Override
    public CashbackGrant save(CashbackGrant grant) {
        store.put(grant.walletId() + "|" + grant.purchaseOrderId(), grant);
        return grant;
    }

    @Override
    public Optional<CashbackGrant> findByWalletAndOrder(String walletId, String purchaseOrderId) {
        return Optional.ofNullable(store.get(walletId + "|" + purchaseOrderId));
    }
}
