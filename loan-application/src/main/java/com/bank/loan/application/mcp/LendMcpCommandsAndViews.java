package com.bank.loan.application.mcp;

import com.bank.loan.domain.mandate.HitlApprovalRequest;
import com.bank.loan.domain.mandate.HitlStatus;
import com.bank.loan.domain.mandate.LendAgentMandate;
import com.bank.loan.domain.mandate.LendToolOperation;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Strict typed command, response, MCP JSON-RPC 2.0, and AsyncAPI outbox payload records for LEND MCP.
 */
public final class LendMcpCommandsAndViews {

    private LendMcpCommandsAndViews() {
    }

    public record CallerPrincipal(String subject, Set<String> roles) {

        public CallerPrincipal {
            if (subject == null || subject.isBlank()) {
                throw new IllegalArgumentException("Caller subject must not be blank");
            }
            if (roles == null || roles.isEmpty()) {
                throw new IllegalArgumentException("Caller roles must not be empty");
            }
            subject = subject.trim();
            Set<String> normalized = new LinkedHashSet<>();
            for (String role : roles) {
                if (role != null && !role.isBlank()) {
                    String upper = role.trim().toUpperCase(Locale.ROOT);
                    if (upper.startsWith("ROLE_")) {
                        upper = upper.substring(5);
                    }
                    if (!upper.isBlank()) {
                        normalized.add(upper);
                    }
                }
            }
            if (normalized.isEmpty()) {
                throw new IllegalArgumentException("Caller roles must not be empty");
            }
            roles = Set.copyOf(normalized);
        }

        public boolean isPrivilegedOperator() {
            return roles.contains("BANKER") || roles.contains("ADMIN");
        }

        public boolean hasRole(String role) {
            if (role == null || role.isBlank()) {
                return false;
            }
            String upper = role.trim().toUpperCase(Locale.ROOT);
            if (upper.startsWith("ROLE_")) {
                upper = upper.substring(5);
            }
            return roles.contains(upper);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record IssueLendMandateRequest(
            @NotBlank @Size(min = 3, max = 64) String mandateId,
            @NotBlank @Size(min = 3, max = 64) String agentId,
            @NotBlank @Size(min = 3, max = 64) String customerRef,
            @NotBlank @Pattern(regexp = "^[A-Z]{3}$") String currency,
            @NotBlank @Pattern(regexp = "^[1-9][0-9]*$") String perTxCapMinorUnits,
            @NotBlank @Pattern(regexp = "^[1-9][0-9]*$") String dailyCapMinorUnits,
            @NotBlank @Pattern(regexp = "^[1-9][0-9]*$") String monthlyCapMinorUnits,
            @NotBlank @Pattern(regexp = "^[0-9]+$") String hitlApprovalThresholdMinorUnits,
            @Min(10) @Max(86400) long hitlTimeoutSeconds,
            @NotEmpty Set<String> allowedCounterparties,
            @NotEmpty Set<LendToolOperation> allowedOperations,
            @NotNull Instant expiresAt) {
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record RevokeLendMandateRequest(
            @NotBlank @Size(min = 3, max = 256) String reason) {
    }

    public record LendMandateResponse(
            String mandateId,
            String agentId,
            String customerRef,
            String currency,
            String perTxCapMinorUnits,
            String dailyCapMinorUnits,
            String monthlyCapMinorUnits,
            String dailySpentMinorUnits,
            String monthlySpentMinorUnits,
            String hitlApprovalThresholdMinorUnits,
            long hitlTimeoutSeconds,
            Set<String> allowedCounterparties,
            Set<LendToolOperation> allowedOperations,
            Instant expiresAt,
            boolean revoked,
            Instant revokedAt,
            String revocationReason,
            long version) {

        public static LendMandateResponse from(LendAgentMandate m) {
            return new LendMandateResponse(
                    m.getMandateId(),
                    m.getAgentId(),
                    m.getCustomerRef(),
                    m.getCurrency().getCurrencyCode(),
                    m.getPerTxCapMinorUnits().toString(),
                    m.getDailyCapMinorUnits().toString(),
                    m.getMonthlyCapMinorUnits().toString(),
                    m.getDailySpentMinorUnits().toString(),
                    m.getMonthlySpentMinorUnits().toString(),
                    m.getHitlApprovalThresholdMinorUnits().toString(),
                    m.getHitlTimeoutSeconds(),
                    m.getAllowedCounterparties(),
                    m.getAllowedOperations(),
                    m.getExpiresAt(),
                    m.isRevoked(),
                    m.getRevokedAt(),
                    m.getRevocationReason(),
                    m.getVersion());
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record ExecuteMcpToolRequest(
            @NotBlank String toolName,
            String walletId,
            @NotBlank @Size(min = 2, max = 128) String counterpartyId,
            @NotBlank @Pattern(regexp = "^[1-9][0-9]*$") String amountMinorUnits,
            @NotBlank @Pattern(regexp = "^[A-Z]{3}$") String currency,
            String referenceId,
            @Min(1) @Max(60) Integer termMonths,
            UUID hitlApprovalId,
            boolean dryRun) {
    }

    public enum ToolOutcome {
        EXECUTED,
        DRY_RUN_ALLOWED,
        DENIED,
        HITL_PENDING
    }

    public record McpToolExecutionResponse(
            UUID executionId,
            String mandateId,
            String toolName,
            LendToolOperation operation,
            String counterpartyId,
            String amountMinorUnits,
            String currency,
            boolean dryRun,
            ToolOutcome outcome,
            UUID hitlApprovalId,
            String referenceResult,
            Instant executedAt) {
    }

    public record McpToolDefinitionResponse(
            String name,
            LendToolOperation operation,
            String description,
            boolean requiresMandate,
            boolean supportsDryRun,
            boolean alwaysRequiresHitl) {
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record McpJsonRpcRequest(
            @NotBlank @Pattern(regexp = "^2\\.0$") String jsonrpc,
            @NotBlank String id,
            @NotBlank @Pattern(regexp = "^(tools/list|tools/call)$") String method,
            ExecuteMcpToolRequest params) {
    }

    public record McpJsonRpcResponse(
            String jsonrpc,
            String id,
            List<McpToolDefinitionResponse> tools,
            McpToolExecutionResponse execution) {
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record DecideHitlApprovalRequest(
            boolean approved,
            @Size(max = 256) String comment) {
    }

    public record HitlApprovalResponse(
            UUID approvalId,
            String mandateId,
            LendToolOperation operation,
            String counterpartyId,
            String amountMinorUnits,
            String currency,
            HitlStatus status,
            Instant requestedAt,
            Instant expiresAt,
            String decidedBy,
            Instant decidedAt) {

        public static HitlApprovalResponse from(HitlApprovalRequest req) {
            return new HitlApprovalResponse(
                    req.approvalId(),
                    req.mandateId(),
                    req.operation(),
                    req.counterpartyId(),
                    req.amountMinorUnits().toString(),
                    req.currency(),
                    req.status(),
                    req.requestedAt(),
                    req.expiresAt(),
                    req.decidedBy(),
                    req.decidedAt());
        }
    }

    public record MandateCreatedPayload(
            String mandateId,
            String agentId,
            String customerRef,
            String currency,
            String perTxCapMinorUnits,
            String dailyCapMinorUnits,
            String monthlyCapMinorUnits,
            Instant expiresAt) {
    }

    public record MandateRevokedPayload(
            String mandateId,
            String reason,
            Instant revokedAt) {
    }

    public record HitlRequestedPayload(
            UUID approvalId,
            String mandateId,
            LendToolOperation operation,
            String counterpartyId,
            String amountMinorUnits,
            String currency,
            Instant expiresAt) {
    }

    public record HitlDecidedPayload(
            UUID approvalId,
            String mandateId,
            HitlStatus status,
            String decidedBy,
            Instant decidedAt) {
    }

    public record ToolExecutedPayload(
            UUID executionId,
            String mandateId,
            String toolName,
            LendToolOperation operation,
            String counterpartyId,
            String amountMinorUnits,
            String currency,
            boolean dryRun) {
    }

    public record ToolDeniedPayload(
            UUID executionId,
            String mandateId,
            String toolName,
            LendToolOperation operation,
            String counterpartyId,
            String amountMinorUnits,
            String currency,
            String denialCode) {
    }
}
