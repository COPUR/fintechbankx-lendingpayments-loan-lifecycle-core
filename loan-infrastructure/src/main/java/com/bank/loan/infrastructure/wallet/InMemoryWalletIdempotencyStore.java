package com.bank.loan.infrastructure.wallet;

import com.bank.loan.application.wallet.IdempotencyConflictException;
import com.bank.loan.application.wallet.WalletIdempotencyPort;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class InMemoryWalletIdempotencyStore implements WalletIdempotencyPort {

    private record StoredEntry(String requestHash, Object response) {
    }

    private final Map<String, StoredEntry> entries = new ConcurrentHashMap<>();

    @Override
    public <T> Optional<T> findReplay(String key, String requestHash, Class<T> responseType) {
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
        entries.putIfAbsent(key, new StoredEntry(requestHash, response));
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
