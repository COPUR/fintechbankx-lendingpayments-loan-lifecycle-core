package com.bank.loan.domain.wallet;

import java.util.Objects;
import java.util.UUID;

public final class WalletId {

    private final String value;

    private WalletId(String value) {
        this.value = Objects.requireNonNull(value, "Wallet ID cannot be null");
    }

    public static WalletId of(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Wallet ID cannot be null or blank");
        }
        return new WalletId(value.trim());
    }

    public static WalletId generate() {
        return new WalletId("WAL-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase());
    }

    public String getValue() {
        return value;
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof WalletId other)) {
            return false;
        }
        return Objects.equals(value, other.value);
    }

    @Override
    public int hashCode() {
        return Objects.hash(value);
    }

    @Override
    public String toString() {
        return value;
    }
}
