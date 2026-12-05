package com.bank.loan.domain.underwriting;

public record InFamilyCashFlowSnapshot(
        long inflowMinor,
        long outflowMinor,
        long refundMinor,
        int topUpCount,
        boolean hasVerifiedActiveWallet,
        long netMonthlyCashFlowMinor,
        long existingActivePrincipalMinor,
        int totalInstallmentCount,
        int paidInstallmentCount,
        int overdueInstallmentCount,
        int onTimeRepaymentRatioBps
) {
}
