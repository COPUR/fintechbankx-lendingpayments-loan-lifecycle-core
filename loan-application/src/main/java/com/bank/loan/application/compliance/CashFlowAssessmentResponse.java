package com.bank.loan.application.compliance;

import com.bank.loan.domain.underwriting.ScoreBand;
import com.bank.loan.domain.underwriting.UnderwritingDecision;

import java.time.Instant;
import java.util.List;

public record CashFlowAssessmentResponse(
        String assessmentId,
        String customerRef,
        String currency,
        long requestedPrincipalMinor,
        int termMonths,
        int lookbackDays,
        boolean walletHistoryConsentGranted,
        String consentId,
        String mandateId,
        int cashFlowScore,
        ScoreBand scoreBand,
        UnderwritingDecision decision,
        long maxEligibleMonthlyInstallmentMinor,
        long recommendedMaxPrincipalMinor,
        long inflowMinor,
        long outflowMinor,
        long refundMinor,
        long netMonthlyCashFlowMinor,
        long existingActivePrincipalMinor,
        int overdueInstallmentCount,
        int onTimeRepaymentRatioBps,
        List<String> reasonCodes,
        Instant evaluatedAt
) {
}
