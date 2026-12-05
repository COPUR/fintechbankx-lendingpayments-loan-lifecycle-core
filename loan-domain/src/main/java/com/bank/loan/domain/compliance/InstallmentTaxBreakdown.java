package com.bank.loan.domain.compliance;

public record InstallmentTaxBreakdown(
        int installmentNumber,
        long principalMinor,
        long interestMinor,
        long bsmvMinor,
        long kkdfMinor,
        long totalInstallmentMinor,
        long remainingPrincipalMinor
) {
}
