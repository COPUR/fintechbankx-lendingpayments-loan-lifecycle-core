package com.bank.loan.application.wallet;

public interface WalletMandatePort {

    void verifyAllowed(String mandateId, String operation, long amountMinorUnits);
}
