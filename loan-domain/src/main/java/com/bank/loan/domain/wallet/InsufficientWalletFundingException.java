package com.bank.loan.domain.wallet;

public class InsufficientWalletFundingException extends RuntimeException {

    public InsufficientWalletFundingException(String message) {
        super(message);
    }
}
