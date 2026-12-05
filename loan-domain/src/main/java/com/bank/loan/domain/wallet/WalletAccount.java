package com.bank.loan.domain.wallet;

import com.bank.shared.kernel.domain.AggregateRoot;
import com.bank.shared.kernel.domain.CustomerId;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Currency;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

public class WalletAccount extends AggregateRoot<WalletId> {

    private final WalletId id;
    private final CustomerId customerId;
    private final KycLevel kycLevel;
    private final Currency currency;
    private WalletStatus status;
    private long balanceMinorUnits;
    private Instant updatedAt;
    private final List<WalletLedgerEntry> entries = new ArrayList<>();

    private WalletAccount(
            WalletId id,
            CustomerId customerId,
            KycLevel kycLevel,
            Currency currency,
            Instant now
    ) {
        this.id = Objects.requireNonNull(id, "walletId must not be null");
        this.customerId = Objects.requireNonNull(customerId, "customerId must not be null");
        this.kycLevel = Objects.requireNonNull(kycLevel, "kycLevel must not be null");
        this.currency = Objects.requireNonNull(currency, "currency must not be null");
        this.status = WalletStatus.ACTIVE;
        this.balanceMinorUnits = 0L;
        this.updatedAt = Objects.requireNonNull(now, "now must not be null");
    }

    public static WalletAccount open(
            WalletId id,
            CustomerId customerId,
            KycLevel kycLevel,
            Currency currency,
            Instant now
    ) {
        if (kycLevel != KycLevel.VERIFIED) {
            throw new IllegalStateException("Wallet opening requires VERIFIED KYC level");
        }
        WalletAccount wallet = new WalletAccount(id, customerId, kycLevel, currency, now);
        wallet.addDomainEvent(new WalletEvents.WalletOpenedEvent(
                UUID.randomUUID().toString(),
                now,
                id.getValue(),
                customerId.getValue(),
                kycLevel,
                currency));
        return wallet;
    }

    public WalletLedgerEntry topUp(
            long amountMinorUnits,
            Currency requestCurrency,
            TopUpRail rail,
            String railReference,
            Instant now
    ) {
        requireActiveAndMatchingCurrency(requestCurrency);
        requirePositiveAmount(amountMinorUnits, "Top-up amount");
        Objects.requireNonNull(rail, "Top-up rail must not be null");
        String ref = requireNonBlank(railReference, "Rail reference");
        Objects.requireNonNull(now, "now must not be null");

        this.balanceMinorUnits = Math.addExact(this.balanceMinorUnits, amountMinorUnits);
        this.updatedAt = now;
        markModified();

        String txId = newTransactionId("TOP");
        WalletLedgerEntry entry = new WalletLedgerEntry(
                txId,
                WalletLedgerEntry.EntryType.CREDIT_TOP_UP,
                amountMinorUnits,
                this.balanceMinorUnits,
                this.currency,
                ref,
                rail.name(),
                now);
        this.entries.add(entry);

        addDomainEvent(new WalletEvents.WalletToppedUpEvent(
                UUID.randomUUID().toString(),
                now,
                id.getValue(),
                txId,
                amountMinorUnits,
                this.balanceMinorUnits,
                this.currency,
                rail,
                ref));
        return entry;
    }

    public SplitTenderAllocation payWithSplitTender(
            String orderId,
            long orderTotalMinorUnits,
            Currency requestCurrency,
            long maxCardFallbackMinorUnits,
            long maxShoppingCreditMinorUnits,
            Instant now
    ) {
        requireActiveAndMatchingCurrency(requestCurrency);
        String validOrderId = requireNonBlank(orderId, "Order ID");
        requirePositiveAmount(orderTotalMinorUnits, "Order total");
        if (maxCardFallbackMinorUnits < 0 || maxShoppingCreditMinorUnits < 0) {
            throw new IllegalArgumentException("Fallback funding caps must not be negative");
        }
        Objects.requireNonNull(now, "now must not be null");

        long walletDebit = Math.min(this.balanceMinorUnits, orderTotalMinorUnits);
        long remainingAfterWallet = orderTotalMinorUnits - walletDebit;
        long cardFallback = Math.min(maxCardFallbackMinorUnits, remainingAfterWallet);
        long remainingAfterCard = remainingAfterWallet - cardFallback;
        long shoppingCredit = Math.min(maxShoppingCreditMinorUnits, remainingAfterCard);
        long uncovered = remainingAfterCard - shoppingCredit;

        if (uncovered > 0) {
            throw new InsufficientWalletFundingException(
                    "Insufficient combined split-tender funding for order " + validOrderId
                            + "; uncovered minor units: " + uncovered);
        }

        this.balanceMinorUnits -= walletDebit;
        this.updatedAt = now;
        markModified();

        String txId = newTransactionId("PAY");
        if (walletDebit > 0) {
            this.entries.add(new WalletLedgerEntry(
                    txId,
                    WalletLedgerEntry.EntryType.DEBIT_CHECKOUT,
                    walletDebit,
                    this.balanceMinorUnits,
                    this.currency,
                    validOrderId,
                    "SPLIT_TENDER",
                    now));
        }

        SplitTenderAllocation allocation = new SplitTenderAllocation(
                validOrderId,
                orderTotalMinorUnits,
                walletDebit,
                cardFallback,
                shoppingCredit,
                this.currency);

        addDomainEvent(new WalletEvents.WalletDebitedEvent(
                UUID.randomUUID().toString(),
                now,
                id.getValue(),
                txId,
                allocation,
                this.balanceMinorUnits));
        return allocation;
    }

    public WalletLedgerEntry refundToWallet(
            String originalOrderId,
            long refundAmountMinorUnits,
            Currency requestCurrency,
            String reason,
            Instant now
    ) {
        requireActiveAndMatchingCurrency(requestCurrency);
        String validOrderId = requireNonBlank(originalOrderId, "Original order ID");
        requirePositiveAmount(refundAmountMinorUnits, "Refund amount");
        String validReason = requireNonBlank(reason, "Refund reason");
        Objects.requireNonNull(now, "now must not be null");

        this.balanceMinorUnits = Math.addExact(this.balanceMinorUnits, refundAmountMinorUnits);
        this.updatedAt = now;
        markModified();

        String txId = newTransactionId("REF");
        WalletLedgerEntry entry = new WalletLedgerEntry(
                txId,
                WalletLedgerEntry.EntryType.CREDIT_REFUND,
                refundAmountMinorUnits,
                this.balanceMinorUnits,
                this.currency,
                validOrderId,
                "INSTANT_REFUND",
                now);
        this.entries.add(entry);

        addDomainEvent(new WalletEvents.WalletRefundedEvent(
                UUID.randomUUID().toString(),
                now,
                id.getValue(),
                txId,
                refundAmountMinorUnits,
                this.balanceMinorUnits,
                this.currency,
                validOrderId,
                validReason));
        return entry;
    }

    public void freeze() {
        this.status = WalletStatus.FROZEN;
        markModified();
    }

    public WalletLedgerEntry creditCashback(
            String campaignId,
            String purchaseOrderId,
            long amountMinorUnits,
            Currency requestCurrency,
            Instant now
    ) {
        requireActiveAndMatchingCurrency(requestCurrency);
        String validCampaign = requireNonBlank(campaignId, "Campaign ID");
        String validOrder = requireNonBlank(purchaseOrderId, "Purchase order ID");
        requirePositiveAmount(amountMinorUnits, "Cashback amount");
        Objects.requireNonNull(now, "now must not be null");

        this.balanceMinorUnits = Math.addExact(this.balanceMinorUnits, amountMinorUnits);
        this.updatedAt = now;
        markModified();

        WalletLedgerEntry entry = new WalletLedgerEntry(
                newTransactionId("CBK"),
                WalletLedgerEntry.EntryType.CREDIT_CASHBACK,
                amountMinorUnits,
                this.balanceMinorUnits,
                this.currency,
                validOrder,
                "CASHBACK:" + validCampaign,
                now);
        this.entries.add(entry);
        return entry;
    }

    public WalletLedgerEntry clawbackCashback(
            String campaignId,
            String purchaseOrderId,
            long amountMinorUnits,
            Currency requestCurrency,
            String reason,
            Instant now
    ) {
        requireActiveAndMatchingCurrency(requestCurrency);
        requireNonBlank(campaignId, "Campaign ID");
        String validOrder = requireNonBlank(purchaseOrderId, "Purchase order ID");
        requireNonBlank(reason, "Clawback reason");
        requirePositiveAmount(amountMinorUnits, "Clawback amount");
        Objects.requireNonNull(now, "now must not be null");

        if (amountMinorUnits > this.balanceMinorUnits) {
            throw new IllegalStateException("Insufficient wallet balance for cashback clawback");
        }
        this.balanceMinorUnits -= amountMinorUnits;
        this.updatedAt = now;
        markModified();

        WalletLedgerEntry entry = new WalletLedgerEntry(
                newTransactionId("CLW"),
                WalletLedgerEntry.EntryType.DEBIT_CASHBACK_CLAWBACK,
                amountMinorUnits,
                this.balanceMinorUnits,
                this.currency,
                validOrder,
                "CLAWBACK",
                now);
        this.entries.add(entry);
        return entry;
    }

    public WalletLedgerEntry debitForPosSettlement(
            String txId,
            long amountMinorUnits,
            Currency requestCurrency,
            String merchantId,
            String rail,
            Instant now
    ) {
        requireActiveAndMatchingCurrency(requestCurrency);
        String validTx = requireNonBlank(txId, "Transaction ID");
        requireNonBlank(merchantId, "Merchant ID");
        String validRail = requireNonBlank(rail, "POS rail");
        requirePositiveAmount(amountMinorUnits, "POS settlement amount");
        Objects.requireNonNull(now, "now must not be null");

        if (amountMinorUnits > this.balanceMinorUnits) {
            throw new InsufficientWalletFundingException(
                    "Insufficient wallet balance for POS capture " + validTx);
        }
        this.balanceMinorUnits -= amountMinorUnits;
        this.updatedAt = now;
        markModified();

        WalletLedgerEntry entry = new WalletLedgerEntry(
                newTransactionId("POS"),
                WalletLedgerEntry.EntryType.DEBIT_POS_CAPTURE,
                amountMinorUnits,
                this.balanceMinorUnits,
                this.currency,
                validTx,
                validRail,
                now);
        this.entries.add(entry);
        return entry;
    }

    public WalletLedgerEntry creditPosRollbackCompensation(
            String txId,
            long amountMinorUnits,
            Currency requestCurrency,
            String reason,
            Instant now
    ) {
        requireActiveAndMatchingCurrency(requestCurrency);
        String validTx = requireNonBlank(txId, "Transaction ID");
        requireNonBlank(reason, "Compensation reason");
        requirePositiveAmount(amountMinorUnits, "Compensation amount");
        Objects.requireNonNull(now, "now must not be null");

        this.balanceMinorUnits = Math.addExact(this.balanceMinorUnits, amountMinorUnits);
        this.updatedAt = now;
        markModified();

        WalletLedgerEntry entry = new WalletLedgerEntry(
                newTransactionId("CMP"),
                WalletLedgerEntry.EntryType.CREDIT_POS_REFUND,
                amountMinorUnits,
                this.balanceMinorUnits,
                this.currency,
                validTx,
                "POS_COMPENSATION",
                now);
        this.entries.add(entry);
        return entry;
    }

    private void requireActiveAndMatchingCurrency(Currency requestCurrency) {
        if (this.status != WalletStatus.ACTIVE) {
            throw new IllegalStateException("Wallet must be ACTIVE for ledger operations, current: " + this.status);
        }
        if (!this.currency.equals(requestCurrency)) {
            throw new IllegalArgumentException(
                    "Currency mismatch: wallet=" + this.currency + ", request=" + requestCurrency);
        }
    }

    private static void requirePositiveAmount(long amountMinorUnits, String label) {
        if (amountMinorUnits <= 0) {
            throw new IllegalArgumentException(label + " must be greater than zero");
        }
    }

    private static String requireNonBlank(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " must not be blank");
        }
        return value.trim();
    }

    private static String newTransactionId(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    @Override
    public WalletId getId() {
        return id;
    }

    public CustomerId getCustomerId() {
        return customerId;
    }

    public KycLevel getKycLevel() {
        return kycLevel;
    }

    public WalletStatus getStatus() {
        return status;
    }

    public long getBalanceMinorUnits() {
        return balanceMinorUnits;
    }

    public Currency getCurrency() {
        return currency;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public List<WalletLedgerEntry> getEntries() {
        return Collections.unmodifiableList(entries);
    }
}
