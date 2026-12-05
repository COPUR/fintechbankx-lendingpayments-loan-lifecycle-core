package com.bank.loan.application.cardqr;

import com.bank.loan.domain.cardqr.EmvTokenStatus;
import com.bank.loan.domain.cardqr.VirtualCardStatus;

import java.time.Instant;

public record VirtualCardView(
        String cardId,
        String walletId,
        String customerRef,
        String cardholderAlias,
        String tokenizedPanHash,
        String maskedPan,
        String currency,
        long perTxLimitMinorUnits,
        long dailyLimitMinorUnits,
        long dailySpentMinorUnits,
        VirtualCardStatus status,
        EmvTokenStatus emvTokenStatus,
        Instant updatedAt
) {
}
