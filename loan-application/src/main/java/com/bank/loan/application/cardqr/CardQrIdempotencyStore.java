package com.bank.loan.application.cardqr;

import com.bank.loan.application.wallet.IdempotencyConflictException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

public class CardQrIdempotencyStore {

    private static final Duration TTL = Duration.ofHours(24);

    public record Entry(
            String requestHash,
            Instant recordedAt,
            Object value,
            String compensatedFailureMessage
    ) {
        public static Entry success(String requestHash, Instant recordedAt, Object value) {
            return new Entry(requestHash, recordedAt, value, null);
        }

        public static Entry compensatedFailure(String requestHash, Instant recordedAt, String failureMessage) {
            return new Entry(requestHash, recordedAt, null, failureMessage);
        }
    }

    private final Clock clock;
    private final Map<String, Entry> entries = new ConcurrentHashMap<>();

    public CardQrIdempotencyStore(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    public Entry find(String operation, String key, String requestHash) {
        String scopedKey = operation + "|" + key;
        Entry entry = entries.get(scopedKey);
        if (entry == null) {
            return null;
        }
        if (Instant.now(clock).isAfter(entry.recordedAt().plus(TTL))) {
            entries.remove(scopedKey, entry);
            return null;
        }
        if (!entry.requestHash().equals(requestHash)) {
            throw new IdempotencyConflictException("Idempotency-Key reused with mismatched payload: " + key);
        }
        return entry;
    }

    public void saveSuccess(String operation, String key, String requestHash, Object value) {
        entries.put(operation + "|" + key, Entry.success(requestHash, Instant.now(clock), value));
    }

    public void saveCompensatedFailure(String operation, String key, String requestHash, String message) {
        entries.put(
                operation + "|" + key,
                Entry.compensatedFailure(requestHash, Instant.now(clock), message));
    }

    public String hashCanonical(String canonicalPayload) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonicalPayload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
