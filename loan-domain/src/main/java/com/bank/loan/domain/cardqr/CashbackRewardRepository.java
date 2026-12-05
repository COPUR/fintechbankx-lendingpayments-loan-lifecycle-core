package com.bank.loan.domain.cardqr;

import java.util.Optional;

public interface CashbackRewardRepository {

    CashbackGrant save(CashbackGrant grant);

    Optional<CashbackGrant> findByWalletAndOrder(String walletId, String purchaseOrderId);
}
