package com.bank.loan.infrastructure.cardqr;

import com.bank.loan.application.cardqr.PosAcquirerException;
import com.bank.loan.application.cardqr.PosAcquirerPort;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Objects;

@Component
public class InMemoryPosAcquirerAdapter implements PosAcquirerPort {

    private static final Duration DEFAULT_ACQUIRE_TIMEOUT = Duration.ofMillis(2500);
    private static final int DEFAULT_MAX_ATTEMPTS = 2;

    private final Duration acquireTimeout;
    private final int maxAttempts;

    public InMemoryPosAcquirerAdapter() {
        this(DEFAULT_ACQUIRE_TIMEOUT, DEFAULT_MAX_ATTEMPTS);
    }

    public InMemoryPosAcquirerAdapter(Duration acquireTimeout, int maxAttempts) {
        if (acquireTimeout == null || acquireTimeout.isNegative() || acquireTimeout.isZero()) {
            throw new IllegalArgumentException("acquireTimeout must be positive");
        }
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be at least 1");
        }
        this.acquireTimeout = acquireTimeout;
        this.maxAttempts = maxAttempts;
    }

    @Override
    public void authorizeAtPos(String txId, String tokenizedPanHash, long amountMinor, String rail) {
        validateRequired(txId, "txId");
        validateRequired(tokenizedPanHash, "tokenizedPanHash");
        validateRequired(rail, "rail");
        if (amountMinor <= 0L) {
            throw new PosAcquirerException("POS authorization amount must be positive");
        }
    }

    @Override
    public void captureAtPos(String txId, long amountMinor, String settlementRef) {
        validateRequired(txId, "txId");
        validateRequired(settlementRef, "settlementRef");
        if (amountMinor <= 0L) {
            throw new PosAcquirerException("POS capture amount must be positive");
        }
    }

    public Duration getAcquireTimeout() {
        return acquireTimeout;
    }

    public int getMaxAttempts() {
        return maxAttempts;
    }

    private static void validateRequired(String value, String label) {
        if (Objects.isNull(value) || value.isBlank()) {
            throw new PosAcquirerException("Missing required POS acquirer parameter: " + label);
        }
    }
}
