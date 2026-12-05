package com.bank.loan.infrastructure.cardqr;

import com.bank.loan.application.cardqr.PosAcquirerPort;
import org.springframework.stereotype.Component;

@Component
public class InMemoryPosAcquirerAdapter implements PosAcquirerPort {

    @Override
    public void authorizeAtPos(String txId, String tokenizedPanHash, long amountMinor, String rail) {
    }

    @Override
    public void captureAtPos(String txId, long amountMinor, String settlementRef) {
    }
}
