package com.bank.loan.domain.wallet;

import com.bank.shared.kernel.domain.CustomerId;

import java.util.List;
import java.util.Optional;

public interface WalletRepository {

    WalletAccount save(WalletAccount wallet);

    Optional<WalletAccount> findById(WalletId walletId);

    boolean existsById(WalletId walletId);

    List<WalletAccount> findByCustomerId(CustomerId customerId);
}
