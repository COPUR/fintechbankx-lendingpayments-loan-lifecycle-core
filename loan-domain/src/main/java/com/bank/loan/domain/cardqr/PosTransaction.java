package com.bank.loan.domain.cardqr;

import java.time.Instant;
import java.util.Currency;
import java.util.Objects;
import java.util.UUID;

public final class PosTransaction {

    private final String txId;
    private final String cardId;
    private final String walletId;
    private final String merchantId;
    private final String terminalId;
    private final String mcc;
    private final PosRail rail;
    private final long authorizedAmountMinorUnits;
    private long capturedAmountMinorUnits;
    private final Currency currency;
    private PosTransactionStatus status;
    private String compensationReason;
    private Instant updatedAt;

    private PosTransaction(
            String txId,
            String cardId,
            String walletId,
            String merchantId,
            String terminalId,
            String mcc,
            PosRail rail,
            long authorizedAmountMinorUnits,
            Currency currency,
            Instant now
    ) {
        this.txId = txId;
        this.cardId = cardId;
        this.walletId = walletId;
        this.merchantId = merchantId;
        this.terminalId = terminalId;
        this.mcc = mcc;
        this.rail = rail;
        this.authorizedAmountMinorUnits = authorizedAmountMinorUnits;
        this.capturedAmountMinorUnits = 0L;
        this.currency = currency;
        this.status = PosTransactionStatus.AUTHORIZED;
        this.updatedAt = now;
    }

    public static PosTransaction authorize(
            String cardId,
            String walletId,
            String merchantId,
            String terminalId,
            String mcc,
            PosRail rail,
            String qrPayload,
            long amountMinorUnits,
            Currency currency,
            Instant now
    ) {
        Objects.requireNonNull(rail, "rail must not be null");
        Objects.requireNonNull(currency, "currency must not be null");
        Objects.requireNonNull(now, "now must not be null");
        if (amountMinorUnits <= 0L) {
            throw new IllegalArgumentException("POS amount must be positive");
        }
        if (rail == PosRail.TR_QR) {
            if (qrPayload == null || !qrPayload.startsWith("000201") || !qrPayload.contains("TR.COM.BKM")) {
                throw new IllegalArgumentException(
                        "TR_QR payload must be a valid EMVCo TR.COM.BKM dynamic QR string");
            }
        }
        String txId = "POS-" + UUID.randomUUID().toString().substring(0, 12).toUpperCase();
        return new PosTransaction(
                txId,
                cardId,
                walletId,
                merchantId,
                terminalId,
                mcc,
                rail,
                amountMinorUnits,
                currency,
                now);
    }

    public void capture(long captureAmountMinorUnits, String settlementRef, Instant now) {
        if (status != PosTransactionStatus.AUTHORIZED) {
            throw new IllegalStateException("POS transaction is not AUTHORIZED: " + status);
        }
        if (settlementRef == null || settlementRef.isBlank()) {
            throw new IllegalArgumentException("settlementRef is required");
        }
        if (captureAmountMinorUnits <= 0L || captureAmountMinorUnits > authorizedAmountMinorUnits) {
            throw new IllegalStateException(
                    "Capture amount exceeds authorized POS hold " + authorizedAmountMinorUnits);
        }
        this.capturedAmountMinorUnits = captureAmountMinorUnits;
        this.status = PosTransactionStatus.CAPTURED;
        this.updatedAt = now;
    }

    public void compensateRollback(String reason, Instant now) {
        this.capturedAmountMinorUnits = 0L;
        this.status = PosTransactionStatus.ROLLED_BACK_COMPENSATED;
        this.compensationReason = reason;
        this.updatedAt = now;
    }

    public String getTxId() {
        return txId;
    }

    public String getCardId() {
        return cardId;
    }

    public String getWalletId() {
        return walletId;
    }

    public String getMerchantId() {
        return merchantId;
    }

    public String getTerminalId() {
        return terminalId;
    }

    public String getMcc() {
        return mcc;
    }

    public PosRail getRail() {
        return rail;
    }

    public long getAuthorizedAmountMinorUnits() {
        return authorizedAmountMinorUnits;
    }

    public long getCapturedAmountMinorUnits() {
        return capturedAmountMinorUnits;
    }

    public Currency getCurrency() {
        return currency;
    }

    public PosTransactionStatus getStatus() {
        return status;
    }

    public String getCompensationReason() {
        return compensationReason;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
