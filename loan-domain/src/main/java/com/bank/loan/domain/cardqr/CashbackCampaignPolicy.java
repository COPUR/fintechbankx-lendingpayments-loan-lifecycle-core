package com.bank.loan.domain.cardqr;

import java.math.BigInteger;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

public final class CashbackCampaignPolicy {

    private static final long DEFAULT_MIN_PURCHASE_MINOR = 100L;
    private static final long DEFAULT_MAX_REWARD_PER_TX_MINOR = 50_000L;

    private final Map<CashbackCategory, Integer> rateBpsByCategory;
    private final long minPurchaseMinorUnits;
    private final long maxCashbackPerTxMinorUnits;

    private CashbackCampaignPolicy(
            Map<CashbackCategory, Integer> rateBpsByCategory,
            long minPurchaseMinorUnits,
            long maxCashbackPerTxMinorUnits
    ) {
        this.rateBpsByCategory = Map.copyOf(rateBpsByCategory);
        this.minPurchaseMinorUnits = minPurchaseMinorUnits;
        this.maxCashbackPerTxMinorUnits = maxCashbackPerTxMinorUnits;
    }

    public static CashbackCampaignPolicy defaultRules() {
        EnumMap<CashbackCategory, Integer> rates = new EnumMap<>(CashbackCategory.class);
        rates.put(CashbackCategory.GROCERY, 300);
        rates.put(CashbackCategory.ELECTRONICS, 200);
        rates.put(CashbackCategory.EV_MARKETPLACE, 500);
        rates.put(CashbackCategory.GENERAL, 100);
        return new CashbackCampaignPolicy(rates, DEFAULT_MIN_PURCHASE_MINOR, DEFAULT_MAX_REWARD_PER_TX_MINOR);
    }

    public CashbackCalculation calculate(CashbackCategory category, long purchaseAmountMinorUnits) {
        Objects.requireNonNull(category, "category must not be null");
        if (purchaseAmountMinorUnits < minPurchaseMinorUnits) {
            throw new IllegalArgumentException(
                    "Purchase amount must be at least " + minPurchaseMinorUnits + " minor units for cashback");
        }
        int rateBps = rateBpsByCategory.getOrDefault(category, 100);
        BigInteger computedBig = BigInteger.valueOf(purchaseAmountMinorUnits)
                .multiply(BigInteger.valueOf(rateBps))
                .add(BigInteger.valueOf(5_000L))
                .divide(BigInteger.valueOf(10_000L));
        long capped = computedBig
                .min(BigInteger.valueOf(maxCashbackPerTxMinorUnits))
                .longValueExact();
        if (capped <= 0L) {
            throw new IllegalArgumentException("Computed cashback must be positive");
        }
        return new CashbackCalculation(rateBps, capped);
    }

    public record CashbackCalculation(int rateBps, long rewardMinorUnits) {
    }
}
