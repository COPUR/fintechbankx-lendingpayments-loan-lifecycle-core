package com.bank.loan.application.mcp;

import com.bank.loan.domain.mandate.LendAgentMandate;
import com.bank.loan.domain.mandate.LendToolOperation;

/**
 * In-family LEND execution port bridging guarded MCP tools to Wallet Ledger and Loan Lifecycle services.
 */
public interface LendWalletLoanActionPort {

    String executeInFamilyAction(
            LendAgentMandate mandate,
            LendToolOperation operation,
            LendMcpCommandsAndViews.ExecuteMcpToolRequest request,
            String idempotencyKey,
            String traceparent);
}
