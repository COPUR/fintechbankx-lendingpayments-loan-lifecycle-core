package com.bank.loan.domain.underwriting;

public class UnderwritingConsentDeniedException extends RuntimeException {

    public UnderwritingConsentDeniedException(String message) {
        super(message);
    }
}
