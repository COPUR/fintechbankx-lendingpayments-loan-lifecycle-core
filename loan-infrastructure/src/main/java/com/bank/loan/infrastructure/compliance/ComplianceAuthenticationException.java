package com.bank.loan.infrastructure.compliance;

import org.springframework.security.core.AuthenticationException;

public class ComplianceAuthenticationException extends AuthenticationException {

    private static final long serialVersionUID = 1L;

    public ComplianceAuthenticationException(String msg) {
        super(msg);
    }

    public ComplianceAuthenticationException(String msg, Throwable cause) {
        super(msg, cause);
    }
}
