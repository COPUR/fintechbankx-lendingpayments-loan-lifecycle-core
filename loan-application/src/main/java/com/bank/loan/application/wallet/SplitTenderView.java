package com.bank.loan.application.wallet;

import java.time.Instant;

public record SplitTenderView(
        String walletId,
        String orderId,
        long orderTotalMinorUnits,
        long walletDebitedMinorUnits,
        long cardFallbackMinorUnits,
        long shoppingCreditMinorUnits,
        long balanceAfterMinorUnits,
        String currency,
        String outboxEventId,
        Instant occurredAtUtc
) {
}
