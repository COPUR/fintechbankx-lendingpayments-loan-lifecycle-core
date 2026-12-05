package com.bank.loan.domain.underwriting;

import com.bank.shared.kernel.domain.CustomerId;

import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.Objects;

public record CashFlowUnderwritingAssessment(
        String assessmentId,
        CustomerId customerId,
        Currency currency,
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
    public CashFlowUnderwritingAssessment {
        Objects.requireNonNull(assessmentId, "assessmentId must not be null");
        Objects.requireNonNull(customerId, "customerId must not be null");
        Objects.requireNonNull(currency, "currency must not be null");
        Objects.requireNonNull(scoreBand, "scoreBand must not be null");
        Objects.requireNonNull(decision, "decision must not be null");
        Objects.requireNonNull(evaluatedAt, "evaluatedAt must not be null");
        reasonCodes = reasonCodes == null ? List.of() : List.copyOf(reasonCodes);
    }
}
