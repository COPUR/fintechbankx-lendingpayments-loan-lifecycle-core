package com.bank.loan.application.wallet;

import com.bank.loan.domain.wallet.KycLevel;

public record OpenWalletCommand(
        String customerRef,
        KycLevel kycLevel,
        String currency
) {
}
