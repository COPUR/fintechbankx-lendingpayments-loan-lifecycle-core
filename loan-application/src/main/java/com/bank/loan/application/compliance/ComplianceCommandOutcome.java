package com.bank.loan.application.compliance;

public record ComplianceCommandOutcome<T>(T body, boolean replay) {
}
