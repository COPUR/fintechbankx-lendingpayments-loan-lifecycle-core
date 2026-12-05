package com.bank.loan.infrastructure.wallet;

import com.bank.loan.domain.wallet.WalletAccount;
import com.bank.loan.domain.wallet.WalletId;
import com.bank.loan.domain.wallet.WalletRepository;
import com.bank.shared.kernel.domain.CustomerId;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Repository
public class InMemoryWalletLedgerRepository implements WalletRepository {

    private final Map<String, WalletAccount> wallets = new ConcurrentHashMap<>();

    @Override
    public WalletAccount save(WalletAccount wallet) {
        wallets.put(wallet.getId().getValue(), wallet);
        return wallet;
    }

    @Override
    public Optional<WalletAccount> findById(WalletId walletId) {
        return Optional.ofNullable(wallets.get(walletId.getValue()));
    }

    @Override
    public boolean existsById(WalletId walletId) {
        return wallets.containsKey(walletId.getValue());
    }

    @Override
    public List<WalletAccount> findByCustomerId(CustomerId customerId) {
        if (customerId == null) {
            return List.of();
        }
        return wallets.values().stream()
                .filter(w -> customerId.equals(w.getCustomerId()))
                .toList();
    }
}
