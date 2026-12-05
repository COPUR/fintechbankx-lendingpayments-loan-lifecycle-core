package com.bank.loan.application.mcp;

import com.bank.loan.application.wallet.IdempotencyConflictException;
import com.bank.loan.domain.mandate.HitlApprovalRepository;
import com.bank.loan.domain.mandate.HitlApprovalRequest;
import com.bank.loan.domain.mandate.HitlApprovalRequiredException;
import com.bank.loan.domain.mandate.HitlStatus;
import com.bank.loan.domain.mandate.LendAgentMandate;
import com.bank.loan.domain.mandate.LendMandateRepository;
import com.bank.loan.domain.mandate.LendToolOperation;
import com.bank.loan.domain.mandate.MandateNotFoundException;
import com.bank.loan.domain.mandate.MandatePolicyViolationException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.math.BigInteger;
import java.time.Clock;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Orchestrates family-local LEND agent mandate policies, default-deny HITL approvals,
 * and guarded Wallet/Lending MCP tool execution with 24h idempotency and CloudEvents outbox.
 */
@Service
@Transactional
public class LendMandateAndMcpService {

    public static final String TOPIC_MANDATE_CREATED = "evt.lend.mandate.created.v1";
    public static final String TOPIC_MANDATE_REVOKED = "evt.lend.mandate.revoked.v1";
    public static final String TOPIC_HITL_REQUESTED = "evt.lend.mcp.hitl-requested.v1";
    public static final String TOPIC_HITL_DECIDED = "evt.lend.mcp.hitl-decided.v1";
    public static final String TOPIC_TOOL_EXECUTED = "evt.lend.mcp.tool-executed.v1";
    public static final String TOPIC_TOOL_DENIED = "evt.lend.mcp.tool-denied.v1";

    private static final Pattern IDEMPOTENCY_PATTERN = Pattern.compile("^[a-zA-Z0-9_-]{16,64}$");

    private final LendMandateRepository mandateRepository;
    private final HitlApprovalRepository hitlRepository;
    private final LendMcpIdempotencyPort idempotencyPort;
    private final LendMcpOutboxPort outboxPort;
    private final LendWalletLoanActionPort actionPort;
    private final Clock clock;
    private final ObjectMapper objectMapper;

    @Autowired
    public LendMandateAndMcpService(
            LendMandateRepository mandateRepository,
            HitlApprovalRepository hitlRepository,
            LendMcpIdempotencyPort idempotencyPort,
            LendMcpOutboxPort outboxPort,
            LendWalletLoanActionPort actionPort,
            Clock clock) {
        this(
                mandateRepository,
                hitlRepository,
                idempotencyPort,
                outboxPort,
                actionPort,
                clock,
                defaultMapper());
    }

    public LendMandateAndMcpService(
            LendMandateRepository mandateRepository,
            HitlApprovalRepository hitlRepository,
            LendMcpIdempotencyPort idempotencyPort,
            LendMcpOutboxPort outboxPort,
            LendWalletLoanActionPort actionPort,
            Clock clock,
            ObjectMapper objectMapper) {
        this.mandateRepository = Objects.requireNonNull(mandateRepository, "mandateRepository must not be null");
        this.hitlRepository = Objects.requireNonNull(hitlRepository, "hitlRepository must not be null");
        this.idempotencyPort = Objects.requireNonNull(idempotencyPort, "idempotencyPort must not be null");
        this.outboxPort = Objects.requireNonNull(outboxPort, "outboxPort must not be null");
        this.actionPort = Objects.requireNonNull(actionPort, "actionPort must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
    }

    public record IssueResult(LendMcpCommandsAndViews.LendMandateResponse response, boolean created) {
    }

    private record ToolFingerprint(String mandateId, LendMcpCommandsAndViews.ExecuteMcpToolRequest request) {
    }

    private record RevokeFingerprint(String mandateId, String reason) {
    }

    private record HitlDecisionFingerprint(UUID approvalId, String actor, boolean approved, String comment) {
    }

    public IssueResult issueMandate(
            LendMcpCommandsAndViews.IssueLendMandateRequest request,
            String idempotencyKey,
            String traceparent) {
        Objects.requireNonNull(request, "request must not be null");
        String key = requireValidIdempotencyKey(idempotencyKey);
        String scopedKey = "ISSUE_MANDATE:" + key;
        String requestHash = idempotencyPort.hashCanonicalObject(request);
        Instant now = Instant.now(clock);

        Optional<LendMcpIdempotencyPort.StoredOutcome> replay =
                idempotencyPort.findActive(scopedKey, requestHash, now);
        if (replay.isPresent()) {
            return new IssueResult(
                    (LendMcpCommandsAndViews.LendMandateResponse) replay.get().response(),
                    false);
        }

        if (mandateRepository.findById(request.mandateId().trim()).isPresent()) {
            throw new IdempotencyConflictException("Mandate already exists: " + request.mandateId());
        }

        LendAgentMandate mandate = LendAgentMandate.issue(
                request.mandateId(),
                request.agentId(),
                request.customerRef(),
                Currency.getInstance(request.currency()),
                new BigInteger(request.perTxCapMinorUnits()),
                new BigInteger(request.dailyCapMinorUnits()),
                new BigInteger(request.monthlyCapMinorUnits()),
                new BigInteger(request.hitlApprovalThresholdMinorUnits()),
                request.hitlTimeoutSeconds(),
                request.allowedCounterparties(),
                request.allowedOperations(),
                request.expiresAt(),
                now);
        mandateRepository.save(mandate);

        String payload = toJson(new LendMcpCommandsAndViews.MandateCreatedPayload(
                mandate.getMandateId(),
                mandate.getAgentId(),
                mandate.getCustomerRef(),
                mandate.getCurrency().getCurrencyCode(),
                mandate.getPerTxCapMinorUnits().toString(),
                mandate.getDailyCapMinorUnits().toString(),
                mandate.getMonthlyCapMinorUnits().toString(),
                mandate.getExpiresAt()));
        outboxPort.enqueueAndPublish(LendMcpOutboxMessage.pending(
                TOPIC_MANDATE_CREATED,
                traceparent,
                mandate.getMandateId(),
                mandate.getMandateId(),
                now,
                payload));

        LendMcpCommandsAndViews.LendMandateResponse response =
                LendMcpCommandsAndViews.LendMandateResponse.from(mandate);
        idempotencyPort.saveSuccess(scopedKey, requestHash, response, now);
        return new IssueResult(response, true);
    }

    @Transactional(readOnly = true)
    public LendMcpCommandsAndViews.LendMandateResponse getMandate(String mandateId) {
        return LendMcpCommandsAndViews.LendMandateResponse.from(loadMandate(mandateId));
    }

    public LendMcpCommandsAndViews.LendMandateResponse revokeMandate(
            String mandateId,
            LendMcpCommandsAndViews.RevokeLendMandateRequest request,
            String idempotencyKey,
            String traceparent) {
        String key = requireValidIdempotencyKey(idempotencyKey);
        String scopedKey = "REVOKE_MANDATE:" + key;
        String requestHash = idempotencyPort.hashCanonicalObject(
                new RevokeFingerprint(mandateId, request.reason()));
        Instant now = Instant.now(clock);

        Optional<LendMcpIdempotencyPort.StoredOutcome> replay =
                idempotencyPort.findActive(scopedKey, requestHash, now);
        if (replay.isPresent()) {
            return (LendMcpCommandsAndViews.LendMandateResponse) replay.get().response();
        }

        LendAgentMandate mandate = loadMandate(mandateId);
        mandate.revoke(request.reason(), now);
        mandateRepository.save(mandate);

        String payload = toJson(new LendMcpCommandsAndViews.MandateRevokedPayload(
                mandate.getMandateId(),
                mandate.getRevocationReason(),
                mandate.getRevokedAt()));
        outboxPort.enqueueAndPublish(LendMcpOutboxMessage.pending(
                TOPIC_MANDATE_REVOKED,
                traceparent,
                mandate.getMandateId(),
                mandate.getMandateId(),
                now,
                payload));

        LendMcpCommandsAndViews.LendMandateResponse response =
                LendMcpCommandsAndViews.LendMandateResponse.from(mandate);
        idempotencyPort.saveSuccess(scopedKey, requestHash, response, now);
        return response;
    }

    public LendMcpCommandsAndViews.HitlApprovalResponse getHitlApproval(UUID approvalId) {
        Instant now = Instant.now(clock);
        HitlApprovalRequest current = hitlRepository.findById(approvalId)
                .orElseThrow(() -> new MandateNotFoundException("HITL approval not found: " + approvalId));
        HitlApprovalRequest updated = current.expireIfTimedOut(now);
        if (updated.status() != current.status()) {
            hitlRepository.save(updated);
        }
        return LendMcpCommandsAndViews.HitlApprovalResponse.from(updated);
    }

    @Transactional(noRollbackFor = MandatePolicyViolationException.class)
    public LendMcpCommandsAndViews.HitlApprovalResponse decideHitlApproval(
            UUID approvalId,
            String actor,
            LendMcpCommandsAndViews.DecideHitlApprovalRequest request,
            String idempotencyKey,
            String traceparent) {
        String key = requireValidIdempotencyKey(idempotencyKey);
        String scopedKey = "HITL_DECIDE:" + key;
        String requestHash = idempotencyPort.hashCanonicalObject(
                new HitlDecisionFingerprint(approvalId, actor, request.approved(), request.comment()));
        Instant now = Instant.now(clock);

        Optional<LendMcpIdempotencyPort.StoredOutcome> replay =
                idempotencyPort.findActive(scopedKey, requestHash, now);
        if (replay.isPresent()) {
            LendMcpIdempotencyPort.StoredOutcome entry = replay.get();
            if (entry.failed()) {
                throw new MandatePolicyViolationException(entry.failureCode(), entry.failureMessage());
            }
            return (LendMcpCommandsAndViews.HitlApprovalResponse) entry.response();
        }

        HitlApprovalRequest current = hitlRepository.findById(approvalId)
                .orElseThrow(() -> new MandateNotFoundException("HITL approval not found: " + approvalId));

        HitlApprovalRequest decided;
        try {
            decided = current.decide(request.approved(), actor, request.comment(), now);
        } catch (MandatePolicyViolationException ex) {
            HitlApprovalRequest expired = current.expireIfTimedOut(now);
            hitlRepository.save(expired);
            String expiredPayload = toJson(new LendMcpCommandsAndViews.HitlDecidedPayload(
                    expired.approvalId(),
                    expired.mandateId(),
                    HitlStatus.EXPIRED,
                    "SYSTEM_DEFAULT_DENY",
                    now));
            outboxPort.enqueueAndPublish(LendMcpOutboxMessage.pending(
                    TOPIC_HITL_DECIDED,
                    traceparent,
                    expired.mandateId(),
                    expired.approvalId().toString(),
                    now,
                    expiredPayload));
            idempotencyPort.saveFailure(
                    scopedKey,
                    requestHash,
                    "MANDATE_VIOLATION",
                    ex.getDenialCode(),
                    ex.getMessage(),
                    approvalId,
                    now);
            throw ex;
        }

        hitlRepository.save(decided);
        String payload = toJson(new LendMcpCommandsAndViews.HitlDecidedPayload(
                decided.approvalId(),
                decided.mandateId(),
                decided.status(),
                decided.decidedBy(),
                decided.decidedAt()));
        outboxPort.enqueueAndPublish(LendMcpOutboxMessage.pending(
                TOPIC_HITL_DECIDED,
                traceparent,
                decided.mandateId(),
                decided.approvalId().toString(),
                now,
                payload));

        LendMcpCommandsAndViews.HitlApprovalResponse response =
                LendMcpCommandsAndViews.HitlApprovalResponse.from(decided);
        idempotencyPort.saveSuccess(scopedKey, requestHash, response, now);
        return response;
    }

    @Transactional(noRollbackFor = {MandatePolicyViolationException.class, HitlApprovalRequiredException.class})
    public LendMcpCommandsAndViews.McpToolExecutionResponse executeTool(
            String mandateId,
            LendMcpCommandsAndViews.ExecuteMcpToolRequest request,
            String idempotencyKey,
            String traceparent) {
        Objects.requireNonNull(request, "request must not be null");
        if (mandateId == null || mandateId.isBlank()) {
            throw new MandatePolicyViolationException(
                    "MANDATE_HEADER_MISSING",
                    "X-Agent-Mandate-ID header is required for guarded LEND MCP tools");
        }
        String normalizedMandateId = mandateId.trim();
        String key = requireValidIdempotencyKey(idempotencyKey);
        String scopedKey = "MCP_EXEC:" + key;
        String requestHash = idempotencyPort.hashCanonicalObject(
                new ToolFingerprint(normalizedMandateId, request));
        Instant now = Instant.now(clock);

        Optional<LendMcpIdempotencyPort.StoredOutcome> replay =
                idempotencyPort.findActive(scopedKey, requestHash, now);
        if (replay.isPresent()) {
            LendMcpIdempotencyPort.StoredOutcome entry = replay.get();
            if (entry.failed()) {
                if ("HITL_REQUIRED".equals(entry.failureType())) {
                    throw new HitlApprovalRequiredException(entry.hitlApprovalId(), entry.failureMessage());
                }
                throw new MandatePolicyViolationException(entry.failureCode(), entry.failureMessage());
            }
            return (LendMcpCommandsAndViews.McpToolExecutionResponse) entry.response();
        }

        LendToolOperation operation = LendMcpToolCatalog.resolveOperation(request.toolName());
        LendAgentMandate mandate = loadMandate(normalizedMandateId);
        BigInteger amount = new BigInteger(request.amountMinorUnits());
        Currency currency = Currency.getInstance(request.currency());
        UUID executionId = UUID.randomUUID();

        try {
            mandate.checkExecutionAllowed(operation, request.counterpartyId(), amount, currency, now);
        } catch (MandatePolicyViolationException ex) {
            recordDenialAndPersist(
                    scopedKey,
                    requestHash,
                    executionId,
                    normalizedMandateId,
                    request,
                    operation,
                    ex,
                    traceparent,
                    now);
            throw ex;
        }

        if (mandate.requiresHitl(operation, amount)) {
            if (request.hitlApprovalId() == null) {
                HitlApprovalRequest hitl = HitlApprovalRequest.pending(
                        normalizedMandateId,
                        operation,
                        request.counterpartyId(),
                        amount,
                        currency.getCurrencyCode(),
                        now,
                        mandate.getHitlTimeoutSeconds());
                hitlRepository.save(hitl);

                String hitlPayload = toJson(new LendMcpCommandsAndViews.HitlRequestedPayload(
                        hitl.approvalId(),
                        normalizedMandateId,
                        operation,
                        request.counterpartyId(),
                        amount.toString(),
                        currency.getCurrencyCode(),
                        hitl.expiresAt()));
                outboxPort.enqueueAndPublish(LendMcpOutboxMessage.pending(
                        TOPIC_HITL_REQUESTED,
                        traceparent,
                        normalizedMandateId,
                        hitl.approvalId().toString(),
                        now,
                        hitlPayload));

                String message = "Human-in-the-loop approval required before executing " + request.toolName();
                idempotencyPort.saveFailure(
                        scopedKey,
                        requestHash,
                        "HITL_REQUIRED",
                        "HITL_APPROVAL_REQUIRED",
                        message,
                        hitl.approvalId(),
                        now);
                throw new HitlApprovalRequiredException(hitl.approvalId(), message);
            }

            HitlApprovalRequest approval = hitlRepository.findById(request.hitlApprovalId())
                    .orElseThrow(() -> new MandateNotFoundException(
                            "HITL approval not found: " + request.hitlApprovalId()));
            HitlApprovalRequest updatedApproval = approval.expireIfTimedOut(now);
            if (updatedApproval.status() != approval.status()) {
                hitlRepository.save(updatedApproval);
            }
            try {
                updatedApproval.assertUsableFor(
                        normalizedMandateId,
                        operation,
                        request.counterpartyId(),
                        amount,
                        currency.getCurrencyCode(),
                        now);
            } catch (MandatePolicyViolationException ex) {
                recordDenialAndPersist(
                        scopedKey,
                        requestHash,
                        executionId,
                        normalizedMandateId,
                        request,
                        operation,
                        ex,
                        traceparent,
                        now);
                throw ex;
            }
        }

        String referenceResult = null;
        LendMcpCommandsAndViews.ToolOutcome outcome;
        if (request.dryRun()) {
            outcome = LendMcpCommandsAndViews.ToolOutcome.DRY_RUN_ALLOWED;
            referenceResult = "DRY_RUN_VERIFIED";
        } else {
            referenceResult = actionPort.executeInFamilyAction(
                    mandate,
                    operation,
                    request,
                    key,
                    traceparent);
            mandate.recordSpend(amount, now);
            mandateRepository.save(mandate);
            outcome = LendMcpCommandsAndViews.ToolOutcome.EXECUTED;
        }

        String executedPayload = toJson(new LendMcpCommandsAndViews.ToolExecutedPayload(
                executionId,
                normalizedMandateId,
                request.toolName(),
                operation,
                request.counterpartyId(),
                amount.toString(),
                currency.getCurrencyCode(),
                request.dryRun()));
        outboxPort.enqueueAndPublish(LendMcpOutboxMessage.pending(
                TOPIC_TOOL_EXECUTED,
                traceparent,
                normalizedMandateId,
                executionId.toString(),
                now,
                executedPayload));

        LendMcpCommandsAndViews.McpToolExecutionResponse response =
                new LendMcpCommandsAndViews.McpToolExecutionResponse(
                        executionId,
                        normalizedMandateId,
                        request.toolName(),
                        operation,
                        request.counterpartyId(),
                        amount.toString(),
                        currency.getCurrencyCode(),
                        request.dryRun(),
                        outcome,
                        request.hitlApprovalId(),
                        referenceResult,
                        now);
        idempotencyPort.saveSuccess(scopedKey, requestHash, response, now);
        return response;
    }

    @Transactional(noRollbackFor = {MandatePolicyViolationException.class, HitlApprovalRequiredException.class})
    public LendMcpCommandsAndViews.McpJsonRpcResponse handleJsonRpc(
            String mandateId,
            LendMcpCommandsAndViews.McpJsonRpcRequest rpcRequest,
            String idempotencyKey,
            String traceparent) {
        if ("tools/list".equals(rpcRequest.method())) {
            return new LendMcpCommandsAndViews.McpJsonRpcResponse(
                    "2.0",
                    rpcRequest.id(),
                    LendMcpToolCatalog.listDefinitions(),
                    null);
        }
        if (rpcRequest.params() == null) {
            throw new IllegalArgumentException("tools/call requires params");
        }
        LendMcpCommandsAndViews.McpToolExecutionResponse execution = executeTool(
                mandateId,
                rpcRequest.params(),
                idempotencyKey,
                traceparent);
        return new LendMcpCommandsAndViews.McpJsonRpcResponse(
                "2.0",
                rpcRequest.id(),
                null,
                execution);
    }

    private void recordDenialAndPersist(
            String scopedKey,
            String requestHash,
            UUID executionId,
            String mandateId,
            LendMcpCommandsAndViews.ExecuteMcpToolRequest request,
            LendToolOperation operation,
            MandatePolicyViolationException ex,
            String traceparent,
            Instant now) {
        String deniedPayload = toJson(new LendMcpCommandsAndViews.ToolDeniedPayload(
                executionId,
                mandateId,
                request.toolName(),
                operation,
                request.counterpartyId(),
                request.amountMinorUnits(),
                request.currency(),
                ex.getDenialCode()));
        outboxPort.enqueueAndPublish(LendMcpOutboxMessage.pending(
                TOPIC_TOOL_DENIED,
                traceparent,
                mandateId,
                executionId.toString(),
                now,
                deniedPayload));
        idempotencyPort.saveFailure(
                scopedKey,
                requestHash,
                "MANDATE_VIOLATION",
                ex.getDenialCode(),
                ex.getMessage(),
                null,
                now);
    }

    private LendAgentMandate loadMandate(String mandateId) {
        return mandateRepository.findById(mandateId)
                .orElseThrow(() -> new MandateNotFoundException("LEND mandate not found: " + mandateId));
    }

    private static String requireValidIdempotencyKey(String key) {
        if (key == null || !IDEMPOTENCY_PATTERN.matcher(key.trim()).matches()) {
            throw new IllegalArgumentException("Idempotency-Key must match ^[a-zA-Z0-9_-]{16,64}$");
        }
        return key.trim();
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize LEND MCP outbox payload", ex);
        }
    }

    private static ObjectMapper defaultMapper() {
        return new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }
}
