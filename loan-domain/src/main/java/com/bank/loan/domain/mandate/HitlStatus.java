package com.bank.loan.domain.mandate;

/**
 * Default-deny HITL approval lifecycle states.
 */
public enum HitlStatus {
    PENDING,
    APPROVED,
    REJECTED,
    EXPIRED,
    CONSUMED
}
