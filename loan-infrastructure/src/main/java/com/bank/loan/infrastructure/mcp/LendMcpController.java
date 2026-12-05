package com.bank.loan.infrastructure.mcp;

import com.bank.loan.application.mcp.LendMandateAndMcpService;
import com.bank.loan.application.mcp.LendMcpCommandsAndViews;
import com.bank.loan.application.mcp.LendMcpToolCatalog;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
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
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader(value = "traceparent", required = false) String traceparent,
            @Valid @RequestBody LendMcpCommandsAndViews.IssueLendMandateRequest request) {
        LendMandateAndMcpService.IssueResult result =
                service.issueMandate(request, idempotencyKey, traceparent);
        HttpStatus status = result.created() ? HttpStatus.CREATED : HttpStatus.OK;
        return ResponseEntity.status(status)
                .location(URI.create("/api/v1/lend/mcp/mandates/" + result.response().mandateId()))
                .header(LendMcpFapiDpopFilter.INTERACTION_ID_HEADER, interactionId)
                .body(result.response());
    }

    @GetMapping("/mandates/{mandateId}")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'BANKER', 'ADMIN', 'AGENT')")
    public ResponseEntity<LendMcpCommandsAndViews.LendMandateResponse> getMandate(
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @PathVariable("mandateId") String mandateId) {
        return ResponseEntity.ok()
                .header(LendMcpFapiDpopFilter.INTERACTION_ID_HEADER, interactionId)
                .body(service.getMandate(mandateId));
    }

    @PostMapping("/mandates/{mandateId}/revoke")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'BANKER', 'ADMIN')")
    public ResponseEntity<LendMcpCommandsAndViews.LendMandateResponse> revokeMandate(
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader(value = "traceparent", required = false) String traceparent,
            @PathVariable("mandateId") String mandateId,
            @Valid @RequestBody LendMcpCommandsAndViews.RevokeLendMandateRequest request) {
        return ResponseEntity.ok()
                .header(LendMcpFapiDpopFilter.INTERACTION_ID_HEADER, interactionId)
                .body(service.revokeMandate(mandateId, request, idempotencyKey, traceparent));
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
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader(value = "X-Agent-Mandate-ID", required = false) String mandateId,
            @RequestHeader(value = "traceparent", required = false) String traceparent,
            @Valid @RequestBody LendMcpCommandsAndViews.ExecuteMcpToolRequest request) {
        return ResponseEntity.ok()
                .header(LendMcpFapiDpopFilter.INTERACTION_ID_HEADER, interactionId)
                .body(service.executeTool(mandateId, request, idempotencyKey, traceparent));
    }

    @PostMapping("/rpc")
    @PreAuthorize("hasAnyRole('AGENT', 'CUSTOMER', 'BANKER', 'ADMIN')")
    public ResponseEntity<LendMcpCommandsAndViews.McpJsonRpcResponse> handleJsonRpc(
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestHeader(value = "X-Agent-Mandate-ID", required = false) String mandateId,
            @RequestHeader(value = "traceparent", required = false) String traceparent,
            @Valid @RequestBody LendMcpCommandsAndViews.McpJsonRpcRequest rpcRequest) {
        return ResponseEntity.ok()
                .header(LendMcpFapiDpopFilter.INTERACTION_ID_HEADER, interactionId)
                .body(service.handleJsonRpc(mandateId, rpcRequest, idempotencyKey, traceparent));
    }

    @GetMapping("/hitl-approvals/{approvalId}")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'BANKER', 'ADMIN', 'AGENT')")
    public ResponseEntity<LendMcpCommandsAndViews.HitlApprovalResponse> getHitlApproval(
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @PathVariable("approvalId") UUID approvalId) {
        return ResponseEntity.ok()
                .header(LendMcpFapiDpopFilter.INTERACTION_ID_HEADER, interactionId)
                .body(service.getHitlApproval(approvalId));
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
        String actor = authentication != null ? authentication.getName() : "human-approver";
        return ResponseEntity.ok()
                .header(LendMcpFapiDpopFilter.INTERACTION_ID_HEADER, interactionId)
                .body(service.decideHitlApproval(
                        approvalId,
                        actor,
                        request,
                        idempotencyKey,
                        traceparent));
    }
}
