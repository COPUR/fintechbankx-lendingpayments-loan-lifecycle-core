package com.bank.loan.domain.underwriting;

import com.bank.loan.domain.Loan;
import com.bank.loan.domain.LoanInstallment;
import com.bank.loan.domain.LoanStatus;
import com.bank.loan.domain.compliance.LoanPurposeCategory;
import com.bank.loan.domain.compliance.TurkishCreditComplianceCalculator;
import com.bank.loan.domain.compliance.TurkishCreditTaxPolicy;
import com.bank.loan.domain.wallet.KycLevel;
import com.bank.loan.domain.wallet.WalletAccount;
import com.bank.loan.domain.wallet.WalletLedgerEntry;
import com.bank.loan.domain.wallet.WalletStatus;
import com.bank.shared.kernel.domain.CustomerId;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Objects;

public final class CashFlowUnderwritingEngine {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100L);
    private static final int MAX_DEBT_SERVICE_SHARE_PCT = 40;

    private CashFlowUnderwritingEngine() {
    }

    public static InFamilyCashFlowSnapshot aggregateSnapshot(
            List<WalletAccount> inFamilyWallets,
            List<Loan> inFamilyLoans,
            Currency currency,
            Instant now,
            int lookbackDays
    ) {
        Objects.requireNonNull(currency, "currency must not be null");
        Objects.requireNonNull(now, "now must not be null");
        Instant cutoff = now.minus(lookbackDays, ChronoUnit.DAYS);

        long inflow = 0L;
        long outflow = 0L;
        long refund = 0L;
        int topUpCount = 0;
        boolean hasVerifiedActiveWallet = false;

        if (inFamilyWallets != null) {
            for (WalletAccount wallet : inFamilyWallets) {
                if (!wallet.getCurrency().equals(currency)) {
                    continue;
                }
                if (wallet.getStatus() == WalletStatus.ACTIVE && wallet.getKycLevel() == KycLevel.VERIFIED) {
                    hasVerifiedActiveWallet = true;
                }
                for (WalletLedgerEntry entry : wallet.getEntries()) {
                    if (!entry.currency().equals(currency) || entry.occurredAt().isBefore(cutoff)) {
                        continue;
                    }
                    switch (entry.entryType()) {
                        case CREDIT_TOP_UP -> {
                            inflow = Math.addExact(inflow, entry.amountMinorUnits());
                            topUpCount++;
                        }
                        case DEBIT_CHECKOUT -> outflow = Math.addExact(outflow, entry.amountMinorUnits());
                        case CREDIT_REFUND -> refund = Math.addExact(refund, entry.amountMinorUnits());
                    }
                }
            }
        }

        long activePrincipal = 0L;
        int totalInstallments = 0;
        int paidInstallments = 0;
        int overdueInstallments = 0;

        if (inFamilyLoans != null) {
            for (Loan loan : inFamilyLoans) {
                if (loan.getStatus() == LoanStatus.ACTIVE || loan.getStatus() == LoanStatus.DISBURSED
                        || loan.getStatus() == LoanStatus.APPROVED) {
                    if (loan.getOutstandingBalance() != null
                            && loan.getOutstandingBalance().getCurrency().equals(currency)) {
                        long minor = loan.getOutstandingBalance().getAmount()
                                .multiply(HUNDRED)
                                .longValueExact();
                        activePrincipal = Math.addExact(activePrincipal, minor);
                    }
                }
                for (LoanInstallment inst : loan.getInstallments()) {
                    totalInstallments++;
                    if (inst.isPaid()) {
                        paidInstallments++;
                    } else if (inst.isOverdue()) {
                        overdueInstallments++;
                    }
                }
            }
        }

        long months = Math.max(1L, lookbackDays / 30L);
        long netTotal = inflow - outflow;
        long netMonthly = netTotal / months;
        int onTimeBps = totalInstallments == 0
                ? 0
                : (int) ((paidInstallments * 10_000L) / totalInstallments);

        return new InFamilyCashFlowSnapshot(
                inflow,
                outflow,
                refund,
                topUpCount,
                hasVerifiedActiveWallet,
                netMonthly,
                activePrincipal,
                totalInstallments,
                paidInstallments,
                overdueInstallments,
                onTimeBps);
    }

    public static CashFlowUnderwritingAssessment evaluate(
            String assessmentId,
            CustomerId customerId,
            Currency currency,
            long requestedPrincipalMinor,
            int termMonths,
            int nominalMonthlyRateBps,
            int lookbackDays,
            boolean walletHistoryConsentGranted,
            String consentId,
            String mandateId,
            List<WalletAccount> inFamilyWallets,
            List<Loan> inFamilyLoans,
            Instant now
    ) {
        Objects.requireNonNull(assessmentId, "assessmentId must not be null");
        Objects.requireNonNull(customerId, "customerId must not be null");
        Objects.requireNonNull(currency, "currency must not be null");
        Objects.requireNonNull(now, "now must not be null");

        if (!"TRY".equals(currency.getCurrencyCode())) {
            throw new IllegalArgumentException("Cash-flow underwriting currently supports TRY currency only");
        }
        if (requestedPrincipalMinor < 100L) {
            throw new IllegalArgumentException("requestedPrincipalMinor must be at least 100");
        }
        if (termMonths < 1 || termMonths > 120) {
            throw new IllegalArgumentException("termMonths must be between 1 and 120");
        }
        if (lookbackDays < 30 || lookbackDays > 365) {
            throw new IllegalArgumentException("lookbackDays must be between 30 and 365");
        }
        if (!walletHistoryConsentGranted || consentId == null || consentId.isBlank()) {
            throw new UnderwritingConsentDeniedException(
                    "Explicit wallet-history consent (walletHistoryConsentGranted=true and consentId) is required");
        }

        InFamilyCashFlowSnapshot snapshot = aggregateSnapshot(
                inFamilyWallets, inFamilyLoans, currency, now, lookbackDays);

        List<String> reasons = new ArrayList<>();
        int score = 200;

        if (snapshot.hasVerifiedActiveWallet()) {
            score += 140;
            reasons.add("VERIFIED_WALLET_ACTIVE");
        } else {
            reasons.add("NO_ACTIVE_VERIFIED_WALLET");
        }

        int activityPoints = Math.min(180, snapshot.topUpCount() * 45);
        score += activityPoints;
        if (snapshot.topUpCount() > 0) {
            reasons.add("IN_FAMILY_WALLET_ACTIVITY_PRESENT");
        }

        if (snapshot.netMonthlyCashFlowMinor() > 0) {
            long netTry = snapshot.netMonthlyCashFlowMinor() / 100L;
            int cashFlowPts = (int) Math.min(280L, 120L + (netTry / 25L));
            score += cashFlowPts;
            reasons.add("POSITIVE_WALLET_NET_INFLOW");
        } else {
            score -= 100;
            reasons.add("NON_POSITIVE_WALLET_NET_FLOW");
        }

        if (snapshot.totalInstallmentCount() == 0) {
            score += 120;
            reasons.add("THIN_FILE_WALLET_CASHFLOW_SCORED");
        } else {
            score += (snapshot.onTimeRepaymentRatioBps() * 180) / 10_000;
            if (snapshot.overdueInstallmentCount() > 0) {
                score -= Math.min(400, snapshot.overdueInstallmentCount() * 200);
                reasons.add("PRIOR_OVERDUE_INSTALLMENTS");
            } else {
                reasons.add("IN_FAMILY_REPAYMENT_HISTORY_PRESENT");
            }
        }

        score = Math.max(0, Math.min(1000, score));

        TurkishCreditTaxPolicy policy = TurkishCreditTaxPolicy.forPurpose(LoanPurposeCategory.CONSUMER_CASH);
        long requestedMonthlyInstallment = TurkishCreditComplianceCalculator.estimateMonthlyInstallmentMinor(
                requestedPrincipalMinor, termMonths, nominalMonthlyRateBps, policy.bsmvBps(), policy.kkdfBps());

        long maxEligibleMonthly = (snapshot.overdueInstallmentCount() > 0 || snapshot.netMonthlyCashFlowMinor() <= 0)
                ? 0L
                : (snapshot.netMonthlyCashFlowMinor() * MAX_DEBT_SERVICE_SHARE_PCT) / 100L;

        long recommendedMaxPrincipal = computeRecommendedMaxPrincipal(
                maxEligibleMonthly,
                requestedPrincipalMinor,
                requestedMonthlyInstallment,
                snapshot.existingActivePrincipalMinor());

        ScoreBand band = classifyBand(score, snapshot);
        UnderwritingDecision decision;
        if (!snapshot.hasVerifiedActiveWallet() || snapshot.overdueInstallmentCount() > 0 || score < 400
                || maxEligibleMonthly == 0L) {
            decision = UnderwritingDecision.DECLINED;
            reasons.add("AFFORDABILITY_OR_RISK_DECLINE");
        } else if (score >= 600 && requestedMonthlyInstallment <= maxEligibleMonthly
                && snapshot.existingActivePrincipalMinor() <= snapshot.inflowMinor() * 2) {
            decision = UnderwritingDecision.APPROVED;
            reasons.add("AFFORDABILITY_CONFIRMED");
        } else if (requestedMonthlyInstallment <= (maxEligibleMonthly * 130L) / 100L && score >= 500) {
            decision = UnderwritingDecision.MANUAL_REVIEW;
            reasons.add("DEBT_TO_CASHFLOW_BORDERLINE");
        } else {
            decision = UnderwritingDecision.DECLINED;
            reasons.add("DEBT_TO_CASHFLOW_EXCEEDED");
        }

        return new CashFlowUnderwritingAssessment(
                assessmentId,
                customerId,
                currency,
                requestedPrincipalMinor,
                termMonths,
                lookbackDays,
                true,
                consentId.trim(),
                mandateId == null || mandateId.isBlank() ? null : mandateId.trim(),
                score,
                band,
                decision,
                maxEligibleMonthly,
                recommendedMaxPrincipal,
                snapshot.inflowMinor(),
                snapshot.outflowMinor(),
                snapshot.refundMinor(),
                snapshot.netMonthlyCashFlowMinor(),
                snapshot.existingActivePrincipalMinor(),
                snapshot.overdueInstallmentCount(),
                snapshot.onTimeRepaymentRatioBps(),
                reasons,
                now);
    }

    private static long computeRecommendedMaxPrincipal(
            long maxEligibleMonthly,
            long requestedPrincipalMinor,
            long requestedMonthlyInstallment,
            long existingActivePrincipalMinor
    ) {
        if (maxEligibleMonthly <= 0L || requestedMonthlyInstallment <= 0L) {
            return 0L;
        }
        long capacitySupported = (requestedPrincipalMinor * maxEligibleMonthly) / requestedMonthlyInstallment;
        long netAfterActive = Math.max(0L, capacitySupported - (existingActivePrincipalMinor / 2L));
        return netAfterActive;
    }

    private static ScoreBand classifyBand(int score, InFamilyCashFlowSnapshot snapshot) {
        if (!snapshot.hasVerifiedActiveWallet() && snapshot.topUpCount() == 0
                && snapshot.totalInstallmentCount() == 0) {
            return ScoreBand.INSUFFICIENT_DATA;
        }
        if (score >= 760) {
            return ScoreBand.PRIME;
        }
        if (score >= 620) {
            return snapshot.totalInstallmentCount() == 0 ? ScoreBand.THIN_FILE_ELIGIBLE : ScoreBand.NEAR_PRIME;
        }
        if (score >= 520 && snapshot.totalInstallmentCount() == 0) {
            return ScoreBand.THIN_FILE_ELIGIBLE;
        }
        return ScoreBand.HIGH_RISK;
    }
}
