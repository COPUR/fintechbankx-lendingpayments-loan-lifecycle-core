package com.bank.loan.application.compliance;

public record InstallmentTaxBreakdownView(
        int installmentNumber,
        long principalMinor,
        long interestMinor,
        long bsmvMinor,
        long kkdfMinor,
        long totalInstallmentMinor,
        long remainingPrincipalMinor
) {
}
