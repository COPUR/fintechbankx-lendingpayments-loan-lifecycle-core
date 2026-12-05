package com.bank.loan.domain.wallet;

import java.util.Optional;

public interface WalletRepository {

    WalletAccount save(WalletAccount wallet);

    Optional<WalletAccount> findById(WalletId walletId);

    boolean existsById(WalletId walletId);
}
