package com.bank.loan.infrastructure.wallet;

import org.springframework.security.core.AuthenticationException;

public class WalletAuthenticationException extends AuthenticationException {

    public WalletAuthenticationException(String message) {
        super(message);
    }

    public WalletAuthenticationException(String message, Throwable cause) {
        super(message, cause);
    }
}
