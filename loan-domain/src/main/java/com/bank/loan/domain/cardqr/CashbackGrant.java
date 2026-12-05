package com.bank.loan.domain.cardqr;

import java.time.Instant;
import java.util.Currency;
import java.util.Objects;

public record CashbackGrant(
        String rewardTxId,
        String walletId,
        String campaignId,
        String purchaseOrderId,
        long earnedMinorUnits,
        long clawedBackMinorUnits,
        Currency currency,
        int rateBps,
        Instant updatedAt
) {

    public CashbackGrant {
        Objects.requireNonNull(rewardTxId, "rewardTxId must not be null");
        Objects.requireNonNull(walletId, "walletId must not be null");
        Objects.requireNonNull(campaignId, "campaignId must not be null");
        Objects.requireNonNull(purchaseOrderId, "purchaseOrderId must not be null");
        Objects.requireNonNull(currency, "currency must not be null");
        Objects.requireNonNull(updatedAt, "updatedAt must not be null");
    }

    public long remainingMinorUnits() {
        return earnedMinorUnits - clawedBackMinorUnits;
    }

    public CashbackGrant withClawback(long deltaMinorUnits, Instant now) {
        if (deltaMinorUnits <= 0 || deltaMinorUnits > remainingMinorUnits()) {
            throw new IllegalStateException(
                    "Clawback amount exceeds remaining earned reward: " + remainingMinorUnits());
        }
        return new CashbackGrant(
                rewardTxId,
                walletId,
                campaignId,
                purchaseOrderId,
                earnedMinorUnits,
                clawedBackMinorUnits + deltaMinorUnits,
                currency,
                rateBps,
                now);
    }
}
