package com.bank.loan.application.cardqr;

public class PosSettlementCompensatedException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public PosSettlementCompensatedException(String message) {
        super(message);
    }
}
