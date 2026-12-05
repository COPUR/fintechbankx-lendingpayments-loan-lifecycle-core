package com.bank.loan.application.wallet;

public record CheckoutSplitTenderCommand(
        String orderId,
        long orderTotalMinorUnits,
        String currency,
        long maxCardFallbackMinorUnits,
        long maxShoppingCreditMinorUnits
) {
}
