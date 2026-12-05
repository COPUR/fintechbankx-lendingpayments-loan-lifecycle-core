package com.bank.loan.domain.mandate;

/**
 * Guarded Wallet & Lending MCP operations enforceable under a family-local LEND agent mandate.
 */
public enum LendToolOperation {
    WALLET_TRANSFER(false),
    WALLET_SPLIT_CHECKOUT(false),
    LOAN_OFFER_QUOTE(false),
    LOAN_OFFER_ACCEPT_HITL(true),
    LOAN_UNDERWRITING_EVALUATE(false);

    private final boolean alwaysRequiresHitl;

    LendToolOperation(boolean alwaysRequiresHitl) {
        this.alwaysRequiresHitl = alwaysRequiresHitl;
    }

    public boolean alwaysRequiresHitl() {
        return alwaysRequiresHitl;
    }
}
