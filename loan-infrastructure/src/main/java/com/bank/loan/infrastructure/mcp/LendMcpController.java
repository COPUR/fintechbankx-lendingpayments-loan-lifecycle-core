package com.bank.loan.infrastructure.mcp;

import com.bank.loan.application.mcp.LendMandateAndMcpService;
import com.bank.loan.application.mcp.LendMcpCommandsAndViews;
import com.bank.loan.application.mcp.LendMcpToolCatalog;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Guarded Wallet & Lending MCP Tool Server & Mandate REST controller (ELMS-37).
 * Strictly typed DTOs only; zero untyped map request or response payloads.
 */
@RestController
@RequestMapping("/api/v1/lend/mcp")
public class LendMcpController {

    private final LendMandateAndMcpService service;

    public LendMcpController(LendMandateAndMcpService service) {
        this.service = Objects.requireNonNull(service, "service must not be null");
    }

    @PostMapping("/mandates")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'BANKER', 'ADMIN')")
    public ResponseEntity<LendMcpCommandsAndViews.LendMandateResponse> issueMandate(
            Authentication authentication,
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader(value = "traceparent", required = false) String traceparent,
            @Valid @RequestBody LendMcpCommandsAndViews.IssueLendMandateRequest request) {
        LendMandateAndMcpService.IssueResult result =
                service.issueMandate(callerFrom(authentication), request, idempotencyKey, traceparent);
        HttpStatus status = result.created() ? HttpStatus.CREATED : HttpStatus.OK;
        return ResponseEntity.status(status)
                .location(URI.create("/api/v1/lend/mcp/mandates/" + result.response().mandateId()))
                .header(LendMcpFapiDpopFilter.INTERACTION_ID_HEADER, interactionId)
                .body(result.response());
    }

    @GetMapping("/mandates/{mandateId}")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'BANKER', 'ADMIN', 'AGENT')")
    public ResponseEntity<LendMcpCommandsAndViews.LendMandateResponse> getMandate(
            Authentication authentication,
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @PathVariable("mandateId") String mandateId) {
        return ResponseEntity.ok()
                .header(LendMcpFapiDpopFilter.INTERACTION_ID_HEADER, interactionId)
                .body(service.getMandate(callerFrom(authentication), mandateId));
    }

    @PostMapping("/mandates/{mandateId}/revoke")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'BANKER', 'ADMIN')")
    public ResponseEntity<LendMcpCommandsAndViews.LendMandateResponse> revokeMandate(
            Authentication authentication,
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader(value = "traceparent", required = false) String traceparent,
            @PathVariable("mandateId") String mandateId,
            @Valid @RequestBody LendMcpCommandsAndViews.RevokeLendMandateRequest request) {
        return ResponseEntity.ok()
                .header(LendMcpFapiDpopFilter.INTERACTION_ID_HEADER, interactionId)
                .body(service.revokeMandate(
                        callerFrom(authentication),
                        mandateId,
                        request,
                        idempotencyKey,
                        traceparent));
    }

    @GetMapping("/tools")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'BANKER', 'ADMIN', 'AGENT')")
    public ResponseEntity<List<LendMcpCommandsAndViews.McpToolDefinitionResponse>> listTools(
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId) {
        return ResponseEntity.ok()
                .header(LendMcpFapiDpopFilter.INTERACTION_ID_HEADER, interactionId)
                .body(LendMcpToolCatalog.listDefinitions());
    }

    @PostMapping("/tools/execute")
    @PreAuthorize("hasAnyRole('AGENT', 'CUSTOMER', 'BANKER', 'ADMIN')")
    public ResponseEntity<LendMcpCommandsAndViews.McpToolExecutionResponse> executeTool(
            Authentication authentication,
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader(value = "X-Agent-Mandate-ID", required = false) String mandateId,
            @RequestHeader(value = "traceparent", required = false) String traceparent,
            @Valid @RequestBody LendMcpCommandsAndViews.ExecuteMcpToolRequest request) {
        return ResponseEntity.ok()
                .header(LendMcpFapiDpopFilter.INTERACTION_ID_HEADER, interactionId)
                .body(service.executeTool(
                        callerFrom(authentication),
                        mandateId,
                        request,
                        idempotencyKey,
                        traceparent));
    }

    @PostMapping("/rpc")
    @PreAuthorize("hasAnyRole('AGENT', 'CUSTOMER', 'BANKER', 'ADMIN')")
    public ResponseEntity<LendMcpCommandsAndViews.McpJsonRpcResponse> handleJsonRpc(
            Authentication authentication,
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestHeader(value = "X-Agent-Mandate-ID", required = false) String mandateId,
            @RequestHeader(value = "traceparent", required = false) String traceparent,
            @Valid @RequestBody LendMcpCommandsAndViews.McpJsonRpcRequest rpcRequest) {
        return ResponseEntity.ok()
                .header(LendMcpFapiDpopFilter.INTERACTION_ID_HEADER, interactionId)
                .body(service.handleJsonRpc(
                        callerFrom(authentication),
                        mandateId,
                        rpcRequest,
                        idempotencyKey,
                        traceparent));
    }

    @GetMapping("/hitl-approvals/{approvalId}")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'BANKER', 'ADMIN', 'AGENT')")
    public ResponseEntity<LendMcpCommandsAndViews.HitlApprovalResponse> getHitlApproval(
            Authentication authentication,
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @PathVariable("approvalId") UUID approvalId) {
        return ResponseEntity.ok()
                .header(LendMcpFapiDpopFilter.INTERACTION_ID_HEADER, interactionId)
                .body(service.getHitlApproval(callerFrom(authentication), approvalId));
    }

    @PostMapping("/hitl-approvals/{approvalId}/decide")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'BANKER', 'ADMIN')")
    public ResponseEntity<LendMcpCommandsAndViews.HitlApprovalResponse> decideHitlApproval(
            Authentication authentication,
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader(value = "traceparent", required = false) String traceparent,
            @PathVariable("approvalId") UUID approvalId,
            @Valid @RequestBody LendMcpCommandsAndViews.DecideHitlApprovalRequest request) {
        return ResponseEntity.ok()
                .header(LendMcpFapiDpopFilter.INTERACTION_ID_HEADER, interactionId)
                .body(service.decideHitlApproval(
                        callerFrom(authentication),
                        approvalId,
                        request,
                        idempotencyKey,
                        traceparent));
    }

    private static LendMcpCommandsAndViews.CallerPrincipal callerFrom(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated() || authentication.getName() == null) {
            throw new AccessDeniedException("Authenticated caller principal is required");
        }
        Set<String> roles = authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        return new LendMcpCommandsAndViews.CallerPrincipal(authentication.getName(), roles);
    }
}
