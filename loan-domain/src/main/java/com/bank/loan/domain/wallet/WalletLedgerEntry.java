package com.bank.loan.domain.wallet;

import java.time.Instant;
import java.util.Currency;
import java.util.Objects;

public record WalletLedgerEntry(
        String transactionId,
        EntryType entryType,
        long amountMinorUnits,
        long balanceAfterMinorUnits,
        Currency currency,
        String referenceId,
        String rail,
        Instant occurredAt
) {

    public WalletLedgerEntry {
        Objects.requireNonNull(transactionId, "transactionId must not be null");
        Objects.requireNonNull(entryType, "entryType must not be null");
        Objects.requireNonNull(currency, "currency must not be null");
        Objects.requireNonNull(referenceId, "referenceId must not be null");
        Objects.requireNonNull(rail, "rail must not be null");
        Objects.requireNonNull(occurredAt, "occurredAt must not be null");
        if (amountMinorUnits <= 0) {
            throw new IllegalArgumentException("Ledger entry amount must be positive");
        }
    }

    public enum EntryType {
        CREDIT_TOP_UP,
        DEBIT_CHECKOUT,
        CREDIT_REFUND,
        CREDIT_CASHBACK,
        DEBIT_CASHBACK_CLAWBACK,
        DEBIT_POS_CAPTURE,
        CREDIT_POS_REFUND
    }
}
