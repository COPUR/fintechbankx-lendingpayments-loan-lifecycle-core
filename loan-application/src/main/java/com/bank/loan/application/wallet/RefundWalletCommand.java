package com.bank.loan.application.wallet;

public record RefundWalletCommand(
        String originalOrderId,
        long refundAmountMinorUnits,
        String currency,
        String reason
) {
}
