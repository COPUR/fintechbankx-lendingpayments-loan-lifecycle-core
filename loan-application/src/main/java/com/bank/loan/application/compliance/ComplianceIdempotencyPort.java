package com.bank.loan.application.compliance;

import java.util.Optional;

public interface ComplianceIdempotencyPort {

    <T> Optional<T> findReplay(String key, String requestHash, Class<T> responseType);

    void save(String key, String requestHash, Object response);

    String hashPayload(String canonicalPayload);
}
