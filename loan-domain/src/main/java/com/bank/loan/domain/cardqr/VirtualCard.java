package com.bank.loan.domain.cardqr;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;

public final class VirtualCard {

    private final String cardId;
    private final String walletId;
    private final String customerRef;
    private final String cardholderAlias;
    private final String tokenizedPanHash;
    private final String maskedPan;
    private final Currency currency;
    private final long perTxLimitMinorUnits;
    private final long dailyLimitMinorUnits;
    private long dailySpentMinorUnits;
    private LocalDate spentDayUtc;
    private VirtualCardStatus status;
    private EmvTokenStatus emvTokenStatus;
    private Instant updatedAt;

    private VirtualCard(
            String cardId,
            String walletId,
            String customerRef,
            String cardholderAlias,
            String tokenizedPanHash,
            String maskedPan,
            Currency currency,
            long perTxLimitMinorUnits,
            long dailyLimitMinorUnits,
            Instant now
    ) {
        this.cardId = cardId;
        this.walletId = walletId;
        this.customerRef = customerRef;
        this.cardholderAlias = cardholderAlias;
        this.tokenizedPanHash = tokenizedPanHash;
        this.maskedPan = maskedPan;
        this.currency = currency;
        this.perTxLimitMinorUnits = perTxLimitMinorUnits;
        this.dailyLimitMinorUnits = dailyLimitMinorUnits;
        this.dailySpentMinorUnits = 0L;
        this.spentDayUtc = now.atZone(ZoneOffset.UTC).toLocalDate();
        this.status = VirtualCardStatus.ACTIVE;
        this.emvTokenStatus = EmvTokenStatus.PROVISIONED;
        this.updatedAt = now;
    }

    public static VirtualCard issue(
            String walletId,
            String customerRef,
            String cardholderAlias,
            Currency currency,
            long perTxLimitMinorUnits,
            long dailyLimitMinorUnits,
            Instant now
    ) {
        if (walletId == null || walletId.isBlank() || customerRef == null || customerRef.isBlank()
                || cardholderAlias == null || cardholderAlias.isBlank()) {
            throw new IllegalArgumentException("walletId, customerRef, and cardholderAlias are required");
        }
        Objects.requireNonNull(currency, "currency must not be null");
        Objects.requireNonNull(now, "now must not be null");
        if (perTxLimitMinorUnits < 100L || dailyLimitMinorUnits < perTxLimitMinorUnits) {
            throw new IllegalArgumentException("Virtual card per-tx and daily limits are invalid");
        }

        String cardId = "CRD-" + UUID.randomUUID().toString().substring(0, 12).toUpperCase();
        String lastFour = String.format("%04d", Math.floorMod(cardId.hashCode(), 10_000));
        String masked = "5400********" + lastFour;
        String tokenHash = sha256Hex(cardId + "|" + walletId + "|" + customerRef + "|" + now);
        return new VirtualCard(
                cardId,
                walletId.trim(),
                customerRef.trim(),
                cardholderAlias.trim(),
                tokenHash,
                masked,
                currency,
                perTxLimitMinorUnits,
                dailyLimitMinorUnits,
                now);
    }

    public void authorizePosSpend(long amountMinorUnits, Currency requestCurrency, Instant now) {
        if (status != VirtualCardStatus.ACTIVE || emvTokenStatus != EmvTokenStatus.PROVISIONED) {
            throw new IllegalStateException("Virtual card is not ACTIVE: " + status);
        }
        if (!currency.equals(requestCurrency)) {
            throw new IllegalArgumentException("Currency mismatch for virtual card " + cardId);
        }
        if (amountMinorUnits <= 0L) {
            throw new IllegalArgumentException("POS spend amount must be positive");
        }
        if (amountMinorUnits > perTxLimitMinorUnits) {
            throw new IllegalStateException("POS authorization exceeds per-tx card limit");
        }
        LocalDate txDay = now.atZone(ZoneOffset.UTC).toLocalDate();
        if (!txDay.equals(spentDayUtc)) {
            dailySpentMinorUnits = 0L;
            spentDayUtc = txDay;
        }
        if (Math.addExact(dailySpentMinorUnits, amountMinorUnits) > dailyLimitMinorUnits) {
            throw new IllegalStateException("POS authorization exceeds daily card spend limit");
        }
        dailySpentMinorUnits += amountMinorUnits;
        updatedAt = now;
    }

    public void releaseDailyHold(long amountMinorUnits, Instant now) {
        releaseDailyHold(amountMinorUnits, now, now);
    }

    public void releaseDailyHold(long amountMinorUnits, Instant authorizationTimestamp, Instant now) {
        Objects.requireNonNull(now, "now must not be null");
        LocalDate holdDay = (authorizationTimestamp != null ? authorizationTimestamp : now)
                .atZone(ZoneOffset.UTC)
                .toLocalDate();
        if (amountMinorUnits > 0L && holdDay.equals(spentDayUtc)) {
            dailySpentMinorUnits = Math.max(0L, dailySpentMinorUnits - amountMinorUnits);
        }
        updatedAt = now;
    }

    public void freeze(String reason, Instant now) {
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("Freeze reason is required");
        }
        if (status == VirtualCardStatus.FROZEN) {
            return;
        }
        status = VirtualCardStatus.FROZEN;
        emvTokenStatus = EmvTokenStatus.SUSPENDED;
        updatedAt = now;
    }

    private static String sha256Hex(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    public String getCardId() {
        return cardId;
    }

    public String getWalletId() {
        return walletId;
    }

    public String getCustomerRef() {
        return customerRef;
    }

    public String getCardholderAlias() {
        return cardholderAlias;
    }

    public String getTokenizedPanHash() {
        return tokenizedPanHash;
    }

    public String getMaskedPan() {
        return maskedPan;
    }

    public Currency getCurrency() {
        return currency;
    }

    public long getPerTxLimitMinorUnits() {
        return perTxLimitMinorUnits;
    }

    public long getDailyLimitMinorUnits() {
        return dailyLimitMinorUnits;
    }

    public long getDailySpentMinorUnits() {
        return dailySpentMinorUnits;
    }

    public VirtualCardStatus getStatus() {
        return status;
    }

    public EmvTokenStatus getEmvTokenStatus() {
        return emvTokenStatus;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
