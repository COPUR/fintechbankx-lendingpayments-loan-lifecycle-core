package com.bank.loan.application.cardqr;

public interface PosAcquirerPort {

    void authorizeAtPos(String txId, String tokenizedPanHash, long amountMinor, String rail);

    void captureAtPos(String txId, long amountMinor, String settlementRef);
}
