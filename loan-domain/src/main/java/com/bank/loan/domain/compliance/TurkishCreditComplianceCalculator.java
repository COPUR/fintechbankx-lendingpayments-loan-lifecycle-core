package com.bank.loan.domain.compliance;

import com.bank.shared.kernel.domain.CustomerId;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Objects;

public final class TurkishCreditComplianceCalculator {

    private static final BigInteger BPS_DENOMINATOR = BigInteger.valueOf(10_000L);
    private static final MathContext MC = MathContext.DECIMAL128;
    private static final int WITHDRAWAL_RIGHTS_DAYS = 14;
    private static final long VALIDITY_DAYS = 15L;

    private TurkishCreditComplianceCalculator() {
    }

    public static PreContractDisclosure calculateDisclosure(
            String disclosureId,
            CustomerId customerId,
            LoanPurposeCategory loanPurpose,
            Currency currency,
            long principalMinor,
            int termMonths,
            int nominalMonthlyRateBps,
            long originationFeeMinor,
            TurkishCreditTaxPolicy policy,
            Instant issuedAt
    ) {
        Objects.requireNonNull(disclosureId, "disclosureId must not be null");
        Objects.requireNonNull(customerId, "customerId must not be null");
        Objects.requireNonNull(loanPurpose, "loanPurpose must not be null");
        Objects.requireNonNull(currency, "currency must not be null");
        Objects.requireNonNull(policy, "policy must not be null");
        Objects.requireNonNull(issuedAt, "issuedAt must not be null");

        if (!"TRY".equals(currency.getCurrencyCode())) {
            throw new IllegalArgumentException("Turkish consumer-credit compliance requires TRY currency");
        }
        if (principalMinor < 100L) {
            throw new IllegalArgumentException("Principal must be at least 100 minor units (1.00 TRY)");
        }
        if (termMonths < 1 || termMonths > 120) {
            throw new IllegalArgumentException("Term months must be between 1 and 120");
        }
        if (nominalMonthlyRateBps < 0 || nominalMonthlyRateBps > 5_000) {
            throw new IllegalArgumentException("nominalMonthlyRateBps must be between 0 and 5000");
        }
        if (originationFeeMinor < 0 || originationFeeMinor >= principalMinor) {
            throw new IllegalArgumentException("originationFeeMinor must be >= 0 and less than principalMinor");
        }

        long feeBsmvMinor = roundHalfUp(
                BigInteger.valueOf(originationFeeMinor).multiply(BigInteger.valueOf(policy.bsmvBps())),
                BPS_DENOMINATOR);
        long feeKkdfMinor = policy.kkdfAppliesToOriginationFee()
                ? roundHalfUp(
                BigInteger.valueOf(originationFeeMinor).multiply(BigInteger.valueOf(policy.kkdfBps())),
                BPS_DENOMINATOR)
                : 0L;

        long totalFeeTax = Math.addExact(feeBsmvMinor, feeKkdfMinor);
        if (Math.addExact(originationFeeMinor, totalFeeTax) >= principalMinor) {
            throw new IllegalArgumentException("Origination fee plus statutory tax must be less than principal");
        }

        long targetTotalInstallment = computeTargetInstallmentMinor(
                principalMinor, termMonths, nominalMonthlyRateBps, policy.bsmvBps(), policy.kkdfBps());

        List<InstallmentTaxBreakdown> schedule = new ArrayList<>(termMonths);
        long remainingPrincipal = principalMinor;
        long totalInterest = 0L;
        long totalBsmv = 0L;
        long totalKkdf = 0L;
        long totalRepayment = 0L;

        for (int i = 1; i <= termMonths; i++) {
            long interestMinor = roundHalfUp(
                    BigInteger.valueOf(remainingPrincipal).multiply(BigInteger.valueOf(nominalMonthlyRateBps)),
                    BPS_DENOMINATOR);
            long bsmvMinor = roundHalfUp(
                    BigInteger.valueOf(interestMinor).multiply(BigInteger.valueOf(policy.bsmvBps())),
                    BPS_DENOMINATOR);
            long kkdfMinor = roundHalfUp(
                    BigInteger.valueOf(interestMinor).multiply(BigInteger.valueOf(policy.kkdfBps())),
                    BPS_DENOMINATOR);

            long principalPart;
            if (i == termMonths) {
                principalPart = remainingPrincipal;
            } else {
                long taxAndInterest = Math.addExact(interestMinor, Math.addExact(bsmvMinor, kkdfMinor));
                long rawPrincipal = targetTotalInstallment - taxAndInterest;
                if (rawPrincipal < 0L) {
                    rawPrincipal = 0L;
                }
                principalPart = Math.min(remainingPrincipal, rawPrincipal);
            }

            remainingPrincipal -= principalPart;
            long totalInstallment = Math.addExact(
                    principalPart,
                    Math.addExact(interestMinor, Math.addExact(bsmvMinor, kkdfMinor)));

            totalInterest = Math.addExact(totalInterest, interestMinor);
            totalBsmv = Math.addExact(totalBsmv, bsmvMinor);
            totalKkdf = Math.addExact(totalKkdf, kkdfMinor);
            totalRepayment = Math.addExact(totalRepayment, totalInstallment);

            schedule.add(new InstallmentTaxBreakdown(
                    i,
                    principalPart,
                    interestMinor,
                    bsmvMinor,
                    kkdfMinor,
                    totalInstallment,
                    remainingPrincipal));
        }

        long netDisbursedMinor = principalMinor - originationFeeMinor - totalFeeTax;
        int effectiveAprBps = solveEffectiveAprBps(netDisbursedMinor, schedule);
        int nominalAnnualRateBps = Math.multiplyExact(nominalMonthlyRateBps, 12);
        long totalTaxMinor = Math.addExact(Math.addExact(totalBsmv, totalKkdf), totalFeeTax);

        return new PreContractDisclosure(
                disclosureId,
                customerId,
                loanPurpose,
                currency,
                principalMinor,
                termMonths,
                nominalMonthlyRateBps,
                nominalAnnualRateBps,
                effectiveAprBps,
                policy.bsmvBps(),
                policy.kkdfBps(),
                totalInterest,
                totalBsmv,
                totalKkdf + feeKkdfMinor,
                originationFeeMinor,
                feeBsmvMinor,
                totalTaxMinor,
                totalRepayment,
                schedule.getFirst().totalInstallmentMinor(),
                WITHDRAWAL_RIGHTS_DAYS,
                policy,
                schedule,
                issuedAt,
                issuedAt.plus(VALIDITY_DAYS, ChronoUnit.DAYS));
    }

    public static long estimateMonthlyInstallmentMinor(
            long principalMinor,
            int termMonths,
            int nominalMonthlyRateBps,
            int bsmvBps,
            int kkdfBps
    ) {
        return computeTargetInstallmentMinor(principalMinor, termMonths, nominalMonthlyRateBps, bsmvBps, kkdfBps);
    }

    private static long computeTargetInstallmentMinor(
            long principalMinor,
            int termMonths,
            int nominalMonthlyRateBps,
            int bsmvBps,
            int kkdfBps
    ) {
        if (nominalMonthlyRateBps == 0) {
            return roundHalfUp(BigInteger.valueOf(principalMinor), BigInteger.valueOf(termMonths));
        }
        BigDecimal monthlyNominal = BigDecimal.valueOf(nominalMonthlyRateBps)
                .divide(BigDecimal.valueOf(10_000L), MC);
        BigDecimal taxMultiplier = BigDecimal.ONE.add(
                BigDecimal.valueOf((long) bsmvBps + kkdfBps).divide(BigDecimal.valueOf(10_000L), MC),
                MC);
        BigDecimal effectiveMonthlyRate = monthlyNominal.multiply(taxMultiplier, MC);
        BigDecimal onePlusR = BigDecimal.ONE.add(effectiveMonthlyRate, MC);
        BigDecimal factor = onePlusR.pow(termMonths, MC);
        BigDecimal numerator = effectiveMonthlyRate.multiply(factor, MC);
        BigDecimal denominator = factor.subtract(BigDecimal.ONE, MC);
        BigDecimal installment = BigDecimal.valueOf(principalMinor)
                .multiply(numerator, MC)
                .divide(denominator, MC);
        return installment.setScale(0, RoundingMode.HALF_UP).longValueExact();
    }

    private static int solveEffectiveAprBps(long netDisbursedMinor, List<InstallmentTaxBreakdown> schedule) {
        long sumInstallments = 0L;
        for (InstallmentTaxBreakdown item : schedule) {
            sumInstallments = Math.addExact(sumInstallments, item.totalInstallmentMinor());
        }
        if (sumInstallments <= netDisbursedMinor) {
            return 0;
        }
        BigDecimal net = BigDecimal.valueOf(netDisbursedMinor);
        BigDecimal low = BigDecimal.ZERO;
        BigDecimal high = BigDecimal.valueOf(2L);
        while (npv(net, schedule, high).compareTo(BigDecimal.ZERO) > 0) {
            high = high.multiply(BigDecimal.TWO, MC);
            if (high.compareTo(BigDecimal.valueOf(100L)) > 0) {
                break;
            }
        }
        for (int iter = 0; iter < 80; iter++) {
            BigDecimal mid = low.add(high, MC).divide(BigDecimal.TWO, MC);
            BigDecimal value = npv(net, schedule, mid);
            if (value.compareTo(BigDecimal.ZERO) > 0) {
                low = mid;
            } else {
                high = mid;
            }
        }
        BigDecimal monthlyRate = low.add(high, MC).divide(BigDecimal.TWO, MC);
        BigDecimal apr = BigDecimal.ONE.add(monthlyRate, MC).pow(12, MC).subtract(BigDecimal.ONE, MC);
        return apr.multiply(BigDecimal.valueOf(10_000L), MC)
                .setScale(0, RoundingMode.HALF_UP)
                .intValueExact();
    }

    private static BigDecimal npv(
            BigDecimal netDisbursed,
            List<InstallmentTaxBreakdown> schedule,
            BigDecimal monthlyRate
    ) {
        BigDecimal pv = BigDecimal.ZERO;
        BigDecimal base = BigDecimal.ONE.add(monthlyRate, MC);
        BigDecimal discount = BigDecimal.ONE;
        for (InstallmentTaxBreakdown item : schedule) {
            discount = discount.multiply(base, MC);
            pv = pv.add(BigDecimal.valueOf(item.totalInstallmentMinor()).divide(discount, MC), MC);
        }
        return pv.subtract(netDisbursed, MC);
    }

    private static long roundHalfUp(BigInteger numerator, BigInteger denominator) {
        BigInteger[] divRem = numerator.divideAndRemainder(denominator);
        BigInteger twiceRem = divRem[1].abs().multiply(BigInteger.TWO);
        if (twiceRem.compareTo(denominator) >= 0) {
            return divRem[0].add(numerator.signum() >= 0 ? BigInteger.ONE : BigInteger.ONE.negate()).longValueExact();
        }
        return divRem[0].longValueExact();
    }
}
