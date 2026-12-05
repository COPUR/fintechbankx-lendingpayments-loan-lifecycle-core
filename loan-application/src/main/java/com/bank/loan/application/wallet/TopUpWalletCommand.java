package com.bank.loan.application.wallet;

import com.bank.loan.domain.wallet.TopUpRail;

public record TopUpWalletCommand(
        long amountMinorUnits,
        String currency,
        TopUpRail rail,
        String railReference
) {
}
