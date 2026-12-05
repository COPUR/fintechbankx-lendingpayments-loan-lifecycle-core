package com.bank.loan.application.cardqr;

public class PosTransactionNotFoundException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public PosTransactionNotFoundException(String message) {
        super(message);
    }
}
