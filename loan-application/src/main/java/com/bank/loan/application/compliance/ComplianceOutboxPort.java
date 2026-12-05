package com.bank.loan.application.compliance;

public interface ComplianceOutboxPort {

    void enqueue(ComplianceOutboxMessage message);
}
