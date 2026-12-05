package com.bank.loan.domain.mandate;

/**
 * Raised when a LEND agent mandate policy check denies a guarded MCP operation.
 */
public class MandatePolicyViolationException extends RuntimeException {

    private final String denialCode;

    public MandatePolicyViolationException(String denialCode, String message) {
        super(message);
        this.denialCode = denialCode;
    }

    public String getDenialCode() {
        return denialCode;
    }
}
