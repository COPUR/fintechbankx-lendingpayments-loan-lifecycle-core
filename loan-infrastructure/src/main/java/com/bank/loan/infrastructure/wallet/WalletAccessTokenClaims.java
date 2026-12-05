package com.bank.loan.infrastructure.wallet;

import java.util.Optional;
import java.util.Set;

public record WalletAccessTokenClaims(
        String subject,
        Set<String> roles,
        Optional<String> dpopJkt
) {
}
