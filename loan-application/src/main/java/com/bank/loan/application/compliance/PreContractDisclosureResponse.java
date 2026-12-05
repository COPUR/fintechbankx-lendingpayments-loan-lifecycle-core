package com.bank.loan.application.compliance;

import com.bank.loan.domain.compliance.LoanPurposeCategory;

import java.time.Instant;
import java.util.List;

public record PreContractDisclosureResponse(
        String disclosureId,
        String customerRef,
        LoanPurposeCategory loanPurpose,
        String currency,
        long principalMinor,
        int termMonths,
        int nominalMonthlyRateBps,
        int nominalAnnualRateBps,
        int effectiveAnnualPercentageRateBps,
        int bsmvBps,
        int kkdfBps,
        long totalInterestMinor,
        long totalBsmvMinor,
        long totalKkdfMinor,
        long originationFeeMinor,
        long originationFeeBsmvMinor,
        long totalTaxMinor,
        long totalRepaymentMinor,
        long firstInstallmentMinor,
        int withdrawalRightsDays,
        String statutoryReference,
        List<String> counselVerificationItems,
        List<InstallmentTaxBreakdownView> schedule,
        Instant issuedAt,
        Instant validUntil
) {
}
