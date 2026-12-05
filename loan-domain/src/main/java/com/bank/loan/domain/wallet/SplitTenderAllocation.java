package com.bank.loan.domain.wallet;

import java.util.Currency;
import java.util.Objects;

public record SplitTenderAllocation(
        String orderId,
        long orderTotalMinorUnits,
        long walletDebitedMinorUnits,
        long cardFallbackMinorUnits,
        long shoppingCreditMinorUnits,
        Currency currency
) {

    public SplitTenderAllocation {
        Objects.requireNonNull(orderId, "orderId must not be null");
        Objects.requireNonNull(currency, "currency must not be null");
    }

    public long totalMinorUnits() {
        return Math.addExact(
                walletDebitedMinorUnits,
                Math.addExact(cardFallbackMinorUnits, shoppingCreditMinorUnits));
    }
}
