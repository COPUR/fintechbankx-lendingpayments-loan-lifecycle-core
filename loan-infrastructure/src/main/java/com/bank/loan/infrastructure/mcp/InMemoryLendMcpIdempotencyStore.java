package com.bank.loan.infrastructure.mcp;

import com.bank.loan.application.mcp.LendMcpIdempotencyPort;
import com.bank.loan.application.wallet.IdempotencyConflictException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.stereotype.Component;

/**
 * 24-hour TTL idempotency store using deterministic canonical JSON SHA-256 hashing.
 */
@Component
public class InMemoryLendMcpIdempotencyStore implements LendMcpIdempotencyPort {

    private static final Duration TTL = Duration.ofHours(24);

    private final ConcurrentMap<String, StoredOutcome> entries = new ConcurrentHashMap<>();
    private final JsonMapper canonicalMapper = JsonMapper.builder()
            .addModule(new JavaTimeModule())
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .build();

    @Override
    public Optional<StoredOutcome> findActive(String scopedKey, String requestHash, Instant now) {
        StoredOutcome existing = entries.get(scopedKey);
        if (existing == null) {
            return Optional.empty();
        }
        if (!now.isBefore(existing.expiresAt())) {
            entries.remove(scopedKey, existing);
            return Optional.empty();
        }
        if (!existing.requestHash().equals(requestHash)) {
            throw new IdempotencyConflictException(
                    "Idempotency-Key reused with mismatched payload: " + scopedKey);
        }
        return Optional.of(existing);
    }

    @Override
    public void saveSuccess(String scopedKey, String requestHash, Object response, Instant now) {
        entries.put(scopedKey, new StoredOutcome(
                scopedKey,
                requestHash,
                response,
                false,
                null,
                null,
                null,
                null,
                now,
                now.plus(TTL)));
    }

    @Override
    public void saveFailure(
            String scopedKey,
            String requestHash,
            String failureType,
            String failureCode,
            String failureMessage,
            UUID hitlApprovalId,
            Instant now) {
        entries.put(scopedKey, new StoredOutcome(
                scopedKey,
                requestHash,
                null,
                true,
                failureType,
                failureCode,
                failureMessage,
                hitlApprovalId,
                now,
                now.plus(TTL)));
    }

    @Override
    public String hashCanonicalObject(Object payload) {
        try {
            byte[] canonicalBytes = canonicalMapper.writeValueAsBytes(payload);
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonicalBytes);
            return "sha256:" + HexFormat.of().formatHex(digest);
        } catch (JsonProcessingException | NoSuchAlgorithmException ex) {
            throw new IllegalStateException("Failed to compute canonical SHA-256 digest", ex);
        }
    }
}
