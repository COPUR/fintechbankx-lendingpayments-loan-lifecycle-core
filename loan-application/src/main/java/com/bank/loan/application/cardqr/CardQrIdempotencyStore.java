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
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

public class CardQrIdempotencyStore {

    private static final Duration TTL = Duration.ofHours(24);
    private static final int MAX_ENTRIES = 10_000;
    private static final int KEY_LOCK_STRIPES = 1024;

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
    private final ConcurrentLinkedQueue<String> insertionOrder = new ConcurrentLinkedQueue<>();
    private final ReentrantLock[] keyLocks = new ReentrantLock[KEY_LOCK_STRIPES];

    public CardQrIdempotencyStore(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        for (int i = 0; i < KEY_LOCK_STRIPES; i++) {
            this.keyLocks[i] = new ReentrantLock();
        }
    }

    public <T> T executeWithKeyLock(String operation, String key, Supplier<T> action) {
        Objects.requireNonNull(action, "action must not be null");
        String scopedKey = operation + "|" + key;
        ReentrantLock lock = keyLocks[Math.floorMod(scopedKey.hashCode(), KEY_LOCK_STRIPES)];
        lock.lock();
        try {
            return action.get();
        } finally {
            lock.unlock();
        }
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
        Instant now = Instant.now(clock);
        putBounded(operation + "|" + key, Entry.success(requestHash, now, value), now);
    }

    public void saveCompensatedFailure(String operation, String key, String requestHash, String message) {
        Instant now = Instant.now(clock);
        putBounded(operation + "|" + key, Entry.compensatedFailure(requestHash, now, message), now);
    }

    public int size() {
        return entries.size();
    }

    private void putBounded(String scopedKey, Entry entry, Instant now) {
        if (entries.size() >= MAX_ENTRIES) {
            pruneExpiredAndEvictOldest(now);
        }
        entries.put(scopedKey, entry);
        insertionOrder.offer(scopedKey);
    }

    private void pruneExpiredAndEvictOldest(Instant now) {
        entries.entrySet().removeIf(e -> now.isAfter(e.getValue().recordedAt().plus(TTL)));
        while (entries.size() >= MAX_ENTRIES) {
            String oldest = insertionOrder.poll();
            if (oldest == null) {
                break;
            }
            entries.remove(oldest);
        }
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
