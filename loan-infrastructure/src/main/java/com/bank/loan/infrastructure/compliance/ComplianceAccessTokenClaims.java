package com.bank.loan.infrastructure.compliance;

import java.util.Optional;
import java.util.Set;

public record ComplianceAccessTokenClaims(
        String subject,
        Set<String> roles,
        Optional<String> dpopJkt
) {
}
