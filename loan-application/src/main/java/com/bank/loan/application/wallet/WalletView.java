package com.bank.loan.application.wallet;

import com.bank.loan.domain.wallet.KycLevel;
import com.bank.loan.domain.wallet.WalletStatus;

import java.time.Instant;

public record WalletView(
        String walletId,
        String customerRef,
        KycLevel kycLevel,
        WalletStatus status,
        long balanceMinorUnits,
        String currency,
        int entryCount,
        Instant updatedAtUtc
) {
}
