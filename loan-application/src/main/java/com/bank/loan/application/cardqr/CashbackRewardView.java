package com.bank.loan.application.cardqr;

import java.time.Instant;

public record CashbackRewardView(
        String rewardTxId,
        String walletId,
        String campaignId,
        String purchaseOrderId,
        long rewardMinorUnits,
        long remainingOrderRewardMinorUnits,
        long walletBalanceAfterMinorUnits,
        String currency,
        int rateBps,
        String outboxEventId,
        Instant occurredAt,
        long shortfallReceivableMinorUnits
) {
}
