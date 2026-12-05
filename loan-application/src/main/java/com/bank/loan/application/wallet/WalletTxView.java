package com.bank.loan.application.wallet;

import java.time.Instant;

public record WalletTxView(
        String walletId,
        String transactionId,
        String entryType,
        long amountMinorUnits,
        long balanceAfterMinorUnits,
        String currency,
        String outboxEventId,
        Instant occurredAtUtc
) {
}
