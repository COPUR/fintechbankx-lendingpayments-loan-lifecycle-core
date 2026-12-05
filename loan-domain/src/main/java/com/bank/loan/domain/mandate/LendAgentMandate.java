package com.bank.loan.domain.mandate;

import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.Objects;
import java.util.Set;

/**
 * Family-local LEND agent mandate aggregate enforcing per-transaction, daily, and monthly minor-unit
 * BigInteger caps, counterparty allow-lists, expiry, immediate revocation, and HITL thresholds.
 */
public final class LendAgentMandate {

    private final String mandateId;
    private final String agentId;
    private final String customerRef;
    private final Currency currency;
    private final BigInteger perTxCapMinorUnits;
    private final BigInteger dailyCapMinorUnits;
    private final BigInteger monthlyCapMinorUnits;
    private final BigInteger hitlApprovalThresholdMinorUnits;
    private final long hitlTimeoutSeconds;
    private final Set<String> allowedCounterparties;
    private final Set<LendToolOperation> allowedOperations;
    private final Instant expiresAt;
    private boolean revoked;
    private Instant revokedAt;
    private String revocationReason;
    private BigInteger dailySpentMinorUnits;
    private BigInteger monthlySpentMinorUnits;
    private LocalDate spendDay;
    private YearMonth spendMonth;
    private long version;

    private LendAgentMandate(
            String mandateId,
            String agentId,
            String customerRef,
            Currency currency,
            BigInteger perTxCapMinorUnits,
            BigInteger dailyCapMinorUnits,
            BigInteger monthlyCapMinorUnits,
            BigInteger hitlApprovalThresholdMinorUnits,
            long hitlTimeoutSeconds,
            Set<String> allowedCounterparties,
            Set<LendToolOperation> allowedOperations,
            Instant expiresAt,
            Instant issuedAt) {
        this.mandateId = mandateId;
        this.agentId = agentId;
        this.customerRef = customerRef;
        this.currency = currency;
        this.perTxCapMinorUnits = perTxCapMinorUnits;
        this.dailyCapMinorUnits = dailyCapMinorUnits;
        this.monthlyCapMinorUnits = monthlyCapMinorUnits;
        this.hitlApprovalThresholdMinorUnits = hitlApprovalThresholdMinorUnits;
        this.hitlTimeoutSeconds = hitlTimeoutSeconds;
        this.allowedCounterparties = Set.copyOf(allowedCounterparties);
        this.allowedOperations = Set.copyOf(allowedOperations);
        this.expiresAt = expiresAt;
        this.revoked = false;
        this.dailySpentMinorUnits = BigInteger.ZERO;
        this.monthlySpentMinorUnits = BigInteger.ZERO;
        this.spendDay = issuedAt.atZone(ZoneOffset.UTC).toLocalDate();
        this.spendMonth = YearMonth.from(this.spendDay);
        this.version = 1L;
    }

    public static LendAgentMandate issue(
            String mandateId,
            String agentId,
            String customerRef,
            Currency currency,
            BigInteger perTxCapMinorUnits,
            BigInteger dailyCapMinorUnits,
            BigInteger monthlyCapMinorUnits,
            BigInteger hitlApprovalThresholdMinorUnits,
            long hitlTimeoutSeconds,
            Set<String> allowedCounterparties,
            Set<LendToolOperation> allowedOperations,
            Instant expiresAt,
            Instant now) {
        requireNonBlank(mandateId, "mandateId");
        requireNonBlank(agentId, "agentId");
        requireNonBlank(customerRef, "customerRef");
        Objects.requireNonNull(currency, "currency must not be null");
        Objects.requireNonNull(perTxCapMinorUnits, "perTxCapMinorUnits must not be null");
        Objects.requireNonNull(dailyCapMinorUnits, "dailyCapMinorUnits must not be null");
        Objects.requireNonNull(monthlyCapMinorUnits, "monthlyCapMinorUnits must not be null");
        Objects.requireNonNull(hitlApprovalThresholdMinorUnits, "hitlApprovalThresholdMinorUnits must not be null");
        Objects.requireNonNull(expiresAt, "expiresAt must not be null");
        Objects.requireNonNull(now, "now must not be null");
        if (perTxCapMinorUnits.signum() <= 0
                || dailyCapMinorUnits.compareTo(perTxCapMinorUnits) < 0
                || monthlyCapMinorUnits.compareTo(dailyCapMinorUnits) < 0
                || hitlApprovalThresholdMinorUnits.signum() < 0) {
            throw new IllegalArgumentException(
                    "Invalid cap hierarchy: 0 < perTxCap <= dailyCap <= monthlyCap and hitlThreshold >= 0");
        }
        if (hitlTimeoutSeconds < 10L || hitlTimeoutSeconds > 86400L) {
            throw new IllegalArgumentException("hitlTimeoutSeconds must be between 10 and 86400");
        }
        if (allowedCounterparties == null || allowedCounterparties.isEmpty()) {
            throw new IllegalArgumentException("allowedCounterparties must not be empty");
        }
        if (allowedOperations == null || allowedOperations.isEmpty()) {
            throw new IllegalArgumentException("allowedOperations must not be empty");
        }
        if (!expiresAt.isAfter(now)) {
            throw new IllegalArgumentException("expiresAt must be in the future");
        }
        return new LendAgentMandate(
                mandateId.trim(),
                agentId.trim(),
                customerRef.trim(),
                currency,
                perTxCapMinorUnits,
                dailyCapMinorUnits,
                monthlyCapMinorUnits,
                hitlApprovalThresholdMinorUnits,
                hitlTimeoutSeconds,
                allowedCounterparties,
                allowedOperations,
                expiresAt,
                now);
    }

    public synchronized void checkExecutionAllowed(
            LendToolOperation operation,
            String counterpartyId,
            BigInteger amountMinorUnits,
            Currency txCurrency,
            Instant now) {
        if (revoked) {
            throw new MandatePolicyViolationException(
                    "MANDATE_REVOKED",
                    "LEND mandate has been revoked: " + mandateId);
        }
        if (!expiresAt.isAfter(now)) {
            throw new MandatePolicyViolationException(
                    "MANDATE_EXPIRED",
                    "LEND mandate has expired: " + mandateId);
        }
        if (!currency.equals(txCurrency)) {
            throw new MandatePolicyViolationException(
                    "MANDATE_CURRENCY_MISMATCH",
                    "Currency " + txCurrency.getCurrencyCode() + " does not match mandate "
                            + currency.getCurrencyCode());
        }
        if (!allowedOperations.contains(operation)) {
            throw new MandatePolicyViolationException(
                    "MANDATE_OPERATION_DENIED",
                    "Operation " + operation + " is outside mandate scope");
        }
        if (counterpartyId == null || !allowedCounterparties.contains(counterpartyId.trim())) {
            throw new MandatePolicyViolationException(
                    "MANDATE_COUNTERPARTY_DENIED",
                    "Counterparty is not on mandate allow-list");
        }
        if (amountMinorUnits == null || amountMinorUnits.signum() <= 0) {
            throw new IllegalArgumentException("amountMinorUnits must be > 0");
        }
        if (amountMinorUnits.compareTo(perTxCapMinorUnits) > 0) {
            throw new MandatePolicyViolationException(
                    "MANDATE_PER_TX_CAP_EXCEEDED",
                    "Amount exceeds per-transaction mandate cap");
        }
        rollPeriodCountersIfNeeded(now);
        if (dailySpentMinorUnits.add(amountMinorUnits).compareTo(dailyCapMinorUnits) > 0) {
            throw new MandatePolicyViolationException(
                    "MANDATE_DAILY_CAP_EXCEEDED",
                    "Amount exceeds daily mandate spend cap");
        }
        if (monthlySpentMinorUnits.add(amountMinorUnits).compareTo(monthlyCapMinorUnits) > 0) {
            throw new MandatePolicyViolationException(
                    "MANDATE_MONTHLY_CAP_EXCEEDED",
                    "Amount exceeds monthly mandate spend cap");
        }
    }

    public boolean requiresHitl(LendToolOperation operation, BigInteger amountMinorUnits) {
        return operation.alwaysRequiresHitl()
                || amountMinorUnits.compareTo(hitlApprovalThresholdMinorUnits) > 0;
    }

    public synchronized void recordSpend(BigInteger amountMinorUnits, Instant now) {
        rollPeriodCountersIfNeeded(now);
        dailySpentMinorUnits = dailySpentMinorUnits.add(amountMinorUnits);
        monthlySpentMinorUnits = monthlySpentMinorUnits.add(amountMinorUnits);
        version++;
    }

    public synchronized void revoke(String reason, Instant now) {
        requireNonBlank(reason, "reason");
        if (this.revoked) {
            return;
        }
        this.revoked = true;
        this.revokedAt = now;
        this.revocationReason = reason.trim();
        this.version++;
    }

    private void rollPeriodCountersIfNeeded(Instant now) {
        LocalDate currentDay = now.atZone(ZoneOffset.UTC).toLocalDate();
        YearMonth currentMonth = YearMonth.from(currentDay);
        if (!currentDay.equals(spendDay)) {
            dailySpentMinorUnits = BigInteger.ZERO;
            spendDay = currentDay;
        }
        if (!currentMonth.equals(spendMonth)) {
            monthlySpentMinorUnits = BigInteger.ZERO;
            spendMonth = currentMonth;
        }
    }

    private static void requireNonBlank(String val, String field) {
        if (val == null || val.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }

    public String getMandateId() {
        return mandateId;
    }

    public String getAgentId() {
        return agentId;
    }

    public String getCustomerRef() {
        return customerRef;
    }

    public Currency getCurrency() {
        return currency;
    }

    public BigInteger getPerTxCapMinorUnits() {
        return perTxCapMinorUnits;
    }

    public BigInteger getDailyCapMinorUnits() {
        return dailyCapMinorUnits;
    }

    public BigInteger getMonthlyCapMinorUnits() {
        return monthlyCapMinorUnits;
    }

    public BigInteger getHitlApprovalThresholdMinorUnits() {
        return hitlApprovalThresholdMinorUnits;
    }

    public long getHitlTimeoutSeconds() {
        return hitlTimeoutSeconds;
    }

    public Set<String> getAllowedCounterparties() {
        return allowedCounterparties;
    }

    public Set<LendToolOperation> getAllowedOperations() {
        return allowedOperations;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public synchronized boolean isRevoked() {
        return revoked;
    }

    public synchronized Instant getRevokedAt() {
        return revokedAt;
    }

    public synchronized String getRevocationReason() {
        return revocationReason;
    }

    public synchronized BigInteger getDailySpentMinorUnits() {
        return dailySpentMinorUnits;
    }

    public synchronized BigInteger getMonthlySpentMinorUnits() {
        return monthlySpentMinorUnits;
    }

    public synchronized long getVersion() {
        return version;
    }
}
