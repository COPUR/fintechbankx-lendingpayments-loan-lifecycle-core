package com.bank.loan.application.compliance;

public interface ComplianceMandatePort {

    void verifyAllowed(String mandateId, String operation, long amountMinorUnits);
}
