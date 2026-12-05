package com.bank.loan.infrastructure.compliance;

import com.bank.loan.application.compliance.ComplianceIdempotencyPort;
import com.bank.loan.application.wallet.IdempotencyConflictException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class InMemoryComplianceIdempotencyStore implements ComplianceIdempotencyPort {

    private static final Duration REPLAY_TTL = Duration.ofHours(24);

    private record StoredEntry(String requestHash, Object response, Instant expiresAt) {}

    private final Clock clock;
    private final Map<String, StoredEntry> entries = new ConcurrentHashMap<>();

    @Autowired
    public InMemoryComplianceIdempotencyStore() {
        this(Clock.systemUTC());
    }

    public InMemoryComplianceIdempotencyStore(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    @Override
    public <T> Optional<T> findReplay(String key, String requestHash, Class<T> responseType) {
        Instant now = clock.instant();
        entries.entrySet().removeIf(entry -> !entry.getValue().expiresAt().isAfter(now));
        StoredEntry existing = entries.get(key);
        if (existing == null) {
            return Optional.empty();
        }
        if (!existing.requestHash().equals(requestHash)) {
            throw new IdempotencyConflictException("Idempotency-Key reused with mismatched payload: " + key);
        }
        return Optional.of(responseType.cast(existing.response()));
    }

    @Override
    public void save(String key, String requestHash, Object response) {
        Instant expiresAt = clock.instant().plus(REPLAY_TTL);
        entries.put(key, new StoredEntry(requestHash, response, expiresAt));
    }

    @Override
    public String hashPayload(String canonicalPayload) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonicalPayload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
