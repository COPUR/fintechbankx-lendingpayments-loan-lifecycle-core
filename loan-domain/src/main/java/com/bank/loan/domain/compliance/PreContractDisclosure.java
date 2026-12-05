package com.bank.loan.domain.compliance;

import com.bank.shared.kernel.domain.CustomerId;

import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.Objects;

public record PreContractDisclosure(
        String disclosureId,
        CustomerId customerId,
        LoanPurposeCategory loanPurpose,
        Currency currency,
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
        TurkishCreditTaxPolicy policy,
        List<InstallmentTaxBreakdown> schedule,
        Instant issuedAt,
        Instant validUntil
) {
    public PreContractDisclosure {
        Objects.requireNonNull(disclosureId, "disclosureId must not be null");
        Objects.requireNonNull(customerId, "customerId must not be null");
        Objects.requireNonNull(loanPurpose, "loanPurpose must not be null");
        Objects.requireNonNull(currency, "currency must not be null");
        Objects.requireNonNull(policy, "policy must not be null");
        Objects.requireNonNull(issuedAt, "issuedAt must not be null");
        Objects.requireNonNull(validUntil, "validUntil must not be null");
        schedule = schedule == null ? List.of() : List.copyOf(schedule);
    }
}
