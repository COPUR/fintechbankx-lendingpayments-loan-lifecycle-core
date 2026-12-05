package com.bank.loan.domain.mandate;

/**
 * Raised when a LEND agent mandate or HITL approval record cannot be located.
 */
public class MandateNotFoundException extends RuntimeException {

    public MandateNotFoundException(String message) {
        super(message);
    }
}
