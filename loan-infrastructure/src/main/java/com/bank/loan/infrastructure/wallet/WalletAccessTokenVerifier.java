package com.bank.loan.infrastructure.wallet;

import java.time.Instant;

public interface WalletAccessTokenVerifier {

    WalletAccessTokenClaims verify(String authorizationHeader, Instant now);
}
