package com.bank.loan.infrastructure.mcp;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Structured RFC 9457 ProblemDetails JSON payload for LEND MCP endpoints.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LendProblemResponse(
        String type,
        String title,
        int status,
        String code,
        String detail,
        String instance,
        String hitlApprovalId) {
}
