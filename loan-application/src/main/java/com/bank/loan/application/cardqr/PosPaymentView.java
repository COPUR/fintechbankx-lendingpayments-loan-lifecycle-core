package com.bank.loan.application.cardqr;

import com.bank.loan.domain.cardqr.PosRail;
import com.bank.loan.domain.cardqr.PosTransactionStatus;

import java.time.Instant;

public record PosPaymentView(
        String txId,
        String cardId,
        String walletId,
        String merchantId,
        String terminalId,
        PosRail rail,
        long authorizedAmountMinorUnits,
        long capturedAmountMinorUnits,
        String currency,
        PosTransactionStatus status,
        String compensationReason,
        String outboxEventId,
        Instant updatedAt
) {
}
