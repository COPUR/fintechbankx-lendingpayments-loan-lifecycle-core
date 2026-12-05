package com.bank.loan.domain;

import com.bank.loan.domain.compliance.InstallmentTaxBreakdown;
import com.bank.loan.domain.compliance.LoanPurposeCategory;
import com.bank.loan.domain.compliance.PreContractDisclosure;
import com.bank.loan.domain.compliance.TurkishCreditComplianceCalculator;
import com.bank.loan.domain.compliance.TurkishCreditTaxPolicy;
import com.bank.loan.domain.underwriting.CashFlowUnderwritingAssessment;
import com.bank.loan.domain.underwriting.CashFlowUnderwritingEngine;
import com.bank.loan.domain.underwriting.ScoreBand;
import com.bank.loan.domain.underwriting.UnderwritingConsentDeniedException;
import com.bank.loan.domain.underwriting.UnderwritingDecision;
import com.bank.loan.domain.wallet.KycLevel;
import com.bank.loan.domain.wallet.TopUpRail;
import com.bank.loan.domain.wallet.WalletAccount;
import com.bank.loan.domain.wallet.WalletId;
import com.bank.shared.kernel.domain.CustomerId;
import com.bank.shared.kernel.domain.Money;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Currency;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TurkishCreditComplianceAndUnderwritingDomainTest {

    private static final Currency TRY = Currency.getInstance("TRY");
    private static final Instant NOW = Instant.parse("2026-12-05T10:00:00Z");

    @Test
    void computesExactMinorUnitBsmvKkdfAnnuityScheduleAndEffectiveAprForConsumerCashLoan() {
        TurkishCreditTaxPolicy policy = TurkishCreditTaxPolicy.forPurpose(LoanPurposeCategory.CONSUMER_CASH);
        assertThat(policy.bsmvBps()).isEqualTo(1500);
        assertThat(policy.kkdfBps()).isEqualTo(1500);
        assertThat(policy.counselVerificationItems()).isNotEmpty();

        PreContractDisclosure disclosure = TurkishCreditComplianceCalculator.calculateDisclosure(
                "DSC-1001",
                CustomerId.of("CUST-TR-100"),
                LoanPurposeCategory.CONSUMER_CASH,
                TRY,
                1_000_000L, // 10,000.00 TRY
                12,
                350, // 3.50% monthly nominal -> 42.00% annual nominal
                5_000L, // 50.00 TRY origination fee
                policy,
                NOW);

        long principalSum = disclosure.schedule().stream().mapToLong(InstallmentTaxBreakdown::principalMinor).sum();
        long interestSum = disclosure.schedule().stream().mapToLong(InstallmentTaxBreakdown::interestMinor).sum();
        long bsmvSum = disclosure.schedule().stream().mapToLong(InstallmentTaxBreakdown::bsmvMinor).sum();
        long kkdfSum = disclosure.schedule().stream().mapToLong(InstallmentTaxBreakdown::kkdfMinor).sum();

        assertThat(principalSum).isEqualTo(1_000_000L);
        assertThat(interestSum).isEqualTo(disclosure.totalInterestMinor());
        assertThat(bsmvSum).isEqualTo(disclosure.totalBsmvMinor());
        assertThat(kkdfSum).isEqualTo(disclosure.totalKkdfMinor());
        assertThat(disclosure.originationFeeBsmvMinor()).isEqualTo(750L); // 15% of 5,000 minor units
        assertThat(disclosure.totalTaxMinor()).isEqualTo(bsmvSum + kkdfSum + 750L);
        assertThat(disclosure.schedule()).hasSize(12);
        assertThat(disclosure.schedule().getLast().remainingPrincipalMinor()).isZero();
        // Effective APR must exceed nominal annual rate due to monthly compounding, BSMV, KKDF, and origination fee
        assertThat(disclosure.nominalAnnualRateBps()).isEqualTo(4200);
        assertThat(disclosure.effectiveAnnualPercentageRateBps()).isGreaterThan(disclosure.nominalAnnualRateBps());
        assertThat(disclosure.withdrawalRightsDays()).isEqualTo(14);
        assertThat(disclosure.validUntil()).isAfter(NOW);
    }

    @Test
    void respectsZeroTaxExemptionForHousingLoanAndZeroNominalInterestWithOriginationFee() {
        TurkishCreditTaxPolicy housing = TurkishCreditTaxPolicy.forPurpose(LoanPurposeCategory.HOUSING_EXEMPT);
        PreContractDisclosure disclosure = TurkishCreditComplianceCalculator.calculateDisclosure(
                "DSC-HOUSING-1",
                CustomerId.of("CUST-TR-200"),
                LoanPurposeCategory.HOUSING_EXEMPT,
                TRY,
                600_000L,
                6,
                0,
                12_000L,
                housing,
                NOW);

        assertThat(disclosure.totalInterestMinor()).isZero();
        assertThat(disclosure.totalBsmvMinor()).isZero();
        assertThat(disclosure.totalKkdfMinor()).isZero();
        assertThat(disclosure.originationFeeBsmvMinor()).isZero();
        assertThat(disclosure.totalRepaymentMinor()).isEqualTo(600_000L);
        assertThat(disclosure.effectiveAnnualPercentageRateBps()).isGreaterThan(0);

        assertThatThrownBy(() -> TurkishCreditComplianceCalculator.calculateDisclosure(
                "DSC-BAD",
                CustomerId.of("CUST-TR-200"),
                LoanPurposeCategory.CONSUMER_CASH,
                Currency.getInstance("USD"),
                100_000L,
                12,
                200,
                0L,
                TurkishCreditTaxPolicy.forPurpose(LoanPurposeCategory.CONSUMER_CASH),
                NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("TRY");
    }

    @Test
    void approvesThinFileApplicantFromVerifiedInFamilyWalletCashFlowAndFailsClosedWithoutConsent() {
        CustomerId customerId = CustomerId.of("CUST-THIN-1");
        WalletAccount wallet = WalletAccount.open(WalletId.of("WLT-THIN-1"), customerId, KycLevel.VERIFIED, TRY,
                NOW.minus(60, ChronoUnit.DAYS));
        wallet.topUp(300_000L, TRY, TopUpRail.BANK_TRANSFER, "EFT-1", NOW.minus(50, ChronoUnit.DAYS));
        wallet.topUp(350_000L, TRY, TopUpRail.BANK_TRANSFER, "EFT-2", NOW.minus(25, ChronoUnit.DAYS));
        wallet.topUp(350_000L, TRY, TopUpRail.CARD, "CARD-3", NOW.minus(5, ChronoUnit.DAYS));
        wallet.payWithSplitTender("ORD-1", 100_000L, TRY, 0L, 0L, NOW.minus(3, ChronoUnit.DAYS));

        CashFlowUnderwritingAssessment approved = CashFlowUnderwritingEngine.evaluate(
                "ASM-THIN-1",
                customerId,
                TRY,
                400_000L, // 4,000 TRY over 12 months
                12,
                300,
                90,
                true,
                "CONSENT-WALLET-1",
                "MND-1",
                List.of(wallet),
                List.of(),
                NOW);

        assertThat(approved.decision()).isEqualTo(UnderwritingDecision.APPROVED);
        assertThat(approved.scoreBand()).isIn(ScoreBand.PRIME, ScoreBand.NEAR_PRIME, ScoreBand.THIN_FILE_ELIGIBLE);
        assertThat(approved.cashFlowScore()).isGreaterThanOrEqualTo(600);
        assertThat(approved.inflowMinor()).isEqualTo(1_000_000L);
        assertThat(approved.outflowMinor()).isEqualTo(100_000L);
        assertThat(approved.netMonthlyCashFlowMinor()).isEqualTo(300_000L);
        assertThat(approved.reasonCodes()).contains("VERIFIED_WALLET_ACTIVE", "THIN_FILE_WALLET_CASHFLOW_SCORED");

        assertThatThrownBy(() -> CashFlowUnderwritingEngine.evaluate(
                "ASM-DENY-1",
                customerId,
                TRY,
                400_000L,
                12,
                300,
                90,
                false,
                null,
                null,
                List.of(wallet),
                List.of(),
                NOW))
                .isInstanceOf(UnderwritingConsentDeniedException.class)
                .hasMessageContaining("consent");
    }

    @Test
    void declinesApplicantWithOverdueInFamilyLoanInstallments() {
        CustomerId customerId = CustomerId.of("CUST-OVERDUE-1");
        WalletAccount wallet = WalletAccount.open(WalletId.of("WLT-OD-1"), customerId, KycLevel.VERIFIED, TRY,
                NOW.minus(40, ChronoUnit.DAYS));
        wallet.topUp(100_000L, TRY, TopUpRail.BANK_TRANSFER, "EFT-9", NOW.minus(10, ChronoUnit.DAYS));

        Loan activeLoan = Loan.create(
                LoanId.generate(),
                customerId,
                Money.of(new BigDecimal("10000.00"), TRY),
                InterestRate.of(24.0),
                LoanTerm.ofMonths(6));
        activeLoan.approve();
        activeLoan.disburse();
        CashFlowUnderwritingAssessment assessment = CashFlowUnderwritingEngine.evaluate(
                "ASM-LOW-1",
                customerId,
                TRY,
                2_500_000L, // huge loan relative to 100,000 inflow over 90 days
                6,
                350,
                90,
                true,
                "CONSENT-WALLET-2",
                null,
                List.of(wallet),
                List.of(activeLoan),
                NOW);

        assertThat(assessment.decision()).isIn(UnderwritingDecision.DECLINED, UnderwritingDecision.MANUAL_REVIEW);
        assertThat(assessment.existingActivePrincipalMinor()).isEqualTo(1_000_000L);

        // Unverified / no-wallet applicant declines with INSUFFICIENT_DATA or DECLINED
        CashFlowUnderwritingAssessment noWallet = CashFlowUnderwritingEngine.evaluate(
                "ASM-NONE-1",
                CustomerId.of("CUST-NOWALLET"),
                TRY,
                100_000L,
                6,
                300,
                90,
                true,
                "CONSENT-NONE-1",
                null,
                List.of(),
                List.of(),
                NOW);
        assertThat(noWallet.decision()).isEqualTo(UnderwritingDecision.DECLINED);
        assertThat(noWallet.scoreBand()).isEqualTo(ScoreBand.INSUFFICIENT_DATA);
    }
}
