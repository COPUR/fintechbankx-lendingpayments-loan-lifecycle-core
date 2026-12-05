package com.bank.loan.application.mcp;

import com.bank.loan.domain.mandate.LendToolOperation;
import java.util.List;
import java.util.Map;

/**
 * Guarded Wallet & Lending MCP tool catalog strictly scoped to Family 3 LEND.
 */
public final class LendMcpToolCatalog {

    private static final List<LendMcpCommandsAndViews.McpToolDefinitionResponse> TOOLS = List.of(
            new LendMcpCommandsAndViews.McpToolDefinitionResponse(
                    "lend_wallet_transfer",
                    LendToolOperation.WALLET_TRANSFER,
                    "Execute a guarded in-family wallet transfer or checkout debit under mandate caps",
                    true,
                    true,
                    false),
            new LendMcpCommandsAndViews.McpToolDefinitionResponse(
                    "lend_wallet_split_checkout",
                    LendToolOperation.WALLET_SPLIT_CHECKOUT,
                    "Execute split-tender checkout across wallet, card fallback, and shopping credit",
                    true,
                    true,
                    false),
            new LendMcpCommandsAndViews.McpToolDefinitionResponse(
                    "lend_loan_offer_quote",
                    LendToolOperation.LOAN_OFFER_QUOTE,
                    "Quote a compliant LEND consumer loan offer (APR, term, principal)",
                    true,
                    true,
                    false),
            new LendMcpCommandsAndViews.McpToolDefinitionResponse(
                    "lend_loan_offer_accept",
                    LendToolOperation.LOAN_OFFER_ACCEPT_HITL,
                    "Accept and originate a consumer loan offer (mandatory HITL confirmation)",
                    true,
                    true,
                    true),
            new LendMcpCommandsAndViews.McpToolDefinitionResponse(
                    "lend_loan_underwriting_check",
                    LendToolOperation.LOAN_UNDERWRITING_EVALUATE,
                    "Evaluate cash-flow and credit underwriting eligibility inside LEND",
                    true,
                    true,
                    false));

    private static final Map<String, LendToolOperation> BY_NAME = Map.of(
            "lend_wallet_transfer", LendToolOperation.WALLET_TRANSFER,
            "lend_wallet_split_checkout", LendToolOperation.WALLET_SPLIT_CHECKOUT,
            "lend_loan_offer_quote", LendToolOperation.LOAN_OFFER_QUOTE,
            "lend_loan_offer_accept", LendToolOperation.LOAN_OFFER_ACCEPT_HITL,
            "lend_loan_underwriting_check", LendToolOperation.LOAN_UNDERWRITING_EVALUATE);

    private LendMcpToolCatalog() {
    }

    public static List<LendMcpCommandsAndViews.McpToolDefinitionResponse> listDefinitions() {
        return TOOLS;
    }

    public static LendToolOperation resolveOperation(String toolName) {
        if (toolName == null || !BY_NAME.containsKey(toolName.trim())) {
            throw new IllegalArgumentException("Unknown guarded LEND MCP tool: " + toolName);
        }
        return BY_NAME.get(toolName.trim());
    }
}
