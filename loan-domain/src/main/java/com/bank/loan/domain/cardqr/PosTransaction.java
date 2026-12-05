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
    private final Instant authorizedAt;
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
        this.authorizedAt = now;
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
            validateTurkishQr(qrPayload);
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

    public void validateCaptureEligibility(long captureAmountMinorUnits, String settlementRef) {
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
    }

    public void capture(long captureAmountMinorUnits, String settlementRef, Instant now) {
        validateCaptureEligibility(captureAmountMinorUnits, settlementRef);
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

    private static void validateTurkishQr(String qrPayload) {
        if (qrPayload == null || qrPayload.isBlank()) {
            throw new IllegalArgumentException(
                    "TR_QR payload must be a valid EMVCo TR.COM.BKM dynamic QR string");
        }
        String trimmed = qrPayload.trim();
        int idx = 0;
        String payloadFormatIndicator = null;
        boolean hasBkmMerchantAccount = false;

        while (idx < trimmed.length()) {
            if (idx + 4 > trimmed.length()) {
                throw new IllegalArgumentException("Malformed EMVCo TLV header in TR_QR payload");
            }
            String tag = trimmed.substring(idx, idx + 2);
            String lenStr = trimmed.substring(idx + 2, idx + 4);
            if (!isTwoDigits(tag) || !isTwoDigits(lenStr)) {
                throw new IllegalArgumentException("Invalid EMVCo TLV tag or length in TR_QR payload");
            }
            int len = Integer.parseInt(lenStr);
            int valueStart = idx + 4;
            int valueEnd = valueStart + len;
            if (valueEnd > trimmed.length()) {
                throw new IllegalArgumentException("Truncated EMVCo TLV value for tag " + tag);
            }
            String value = trimmed.substring(valueStart, valueEnd);
            int tagNum = Integer.parseInt(tag);

            if (tagNum == 0) {
                payloadFormatIndicator = value;
            } else if (tagNum >= 26 && tagNum <= 51 && value.contains("TR.COM.BKM")) {
                hasBkmMerchantAccount = true;
            } else if (tagNum == 63) {
                if (len != 4 || valueEnd != trimmed.length()) {
                    throw new IllegalArgumentException("EMVCo Tag 63 CRC must be 4 chars at end of payload");
                }
                String expectedCrc = computeEmvCrc16(trimmed.substring(0, idx + 4));
                if (!expectedCrc.equalsIgnoreCase(value)) {
                    throw new IllegalArgumentException("EMVCo TR_QR CRC-16/CCITT checksum mismatch");
                }
            }
            idx = valueEnd;
        }

        if (!"01".equals(payloadFormatIndicator) || !hasBkmMerchantAccount) {
            throw new IllegalArgumentException(
                    "TR_QR payload must declare format 01 and TR.COM.BKM in tags 26-51");
        }
    }

    private static boolean isTwoDigits(String value) {
        return value.length() == 2
                && value.charAt(0) >= '0' && value.charAt(0) <= '9'
                && value.charAt(1) >= '0' && value.charAt(1) <= '9';
    }

    public static String computeEmvCrc16(String dataBeforeCrcValue) {
        int crc = 0xFFFF;
        for (int i = 0; i < dataBeforeCrcValue.length(); i++) {
            int b = dataBeforeCrcValue.charAt(i) & 0xFF;
            crc ^= (b << 8);
            for (int bit = 0; bit < 8; bit++) {
                if ((crc & 0x8000) != 0) {
                    crc = ((crc << 1) ^ 0x1021) & 0xFFFF;
                } else {
                    crc = (crc << 1) & 0xFFFF;
                }
            }
        }
        return String.format("%04X", crc & 0xFFFF);
    }

    public Instant getAuthorizedAt() {
        return authorizedAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
