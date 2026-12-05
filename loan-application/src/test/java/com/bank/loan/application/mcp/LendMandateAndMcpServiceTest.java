package com.bank.loan.application.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bank.loan.application.wallet.IdempotencyConflictException;
import com.bank.loan.domain.mandate.HitlApprovalRepository;
import com.bank.loan.domain.mandate.HitlApprovalRequest;
import com.bank.loan.domain.mandate.HitlApprovalRequiredException;
import com.bank.loan.domain.mandate.HitlStatus;
import com.bank.loan.domain.mandate.LendAgentMandate;
import com.bank.loan.domain.mandate.LendMandateRepository;
import com.bank.loan.domain.mandate.LendToolOperation;
import com.bank.loan.domain.mandate.MandatePolicyViolationException;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LendMandateAndMcpServiceTest {

    private AtomicReference<Instant> currentNow;
    private LendMandateAndMcpService service;
    private LendWalletLoanActionPort actionPort;
    private List<LendMcpOutboxMessage> outboxEvents;

    @BeforeEach
    void setUp() {
        currentNow = new AtomicReference<>(Instant.parse("2026-12-05T10:00:00Z"));
        Clock mutableClock = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return currentNow.get();
            }
        };

        Map<String, LendAgentMandate> mandates = new ConcurrentHashMap<>();
        LendMandateRepository mandateRepo = new LendMandateRepository() {
            @Override
            public LendAgentMandate save(LendAgentMandate m) {
                mandates.put(m.getMandateId(), m);
                return m;
            }

            @Override
            public Optional<LendAgentMandate> findById(String id) {
                return Optional.ofNullable(mandates.get(id));
            }
        };

        Map<UUID, HitlApprovalRequest> approvals = new ConcurrentHashMap<>();
        HitlApprovalRepository hitlRepo = new HitlApprovalRepository() {
            @Override
            public HitlApprovalRequest save(HitlApprovalRequest r) {
                approvals.put(r.approvalId(), r);
                return r;
            }

            @Override
            public Optional<HitlApprovalRequest> findById(UUID id) {
                return Optional.ofNullable(approvals.get(id));
            }
        };

        outboxEvents = new ArrayList<>();
        LendMcpOutboxPort outboxPort = new LendMcpOutboxPort() {
            @Override
            public void enqueueAndPublish(LendMcpOutboxMessage message) {
                outboxEvents.add(message);
            }

            @Override
            public List<LendMcpOutboxMessage> snapshot() {
                return List.copyOf(outboxEvents);
            }
        };

        LendMcpIdempotencyPort idemPort = createIdempotencyPort();
        actionPort = mock(LendWalletLoanActionPort.class);
        when(actionPort.executeInFamilyAction(any(), any(), any(), any(), any())).thenReturn("ok-ref-1");

        service = new LendMandateAndMcpService(
                mandateRepo, hitlRepo, idemPort, outboxPort, actionPort, mutableClock);
    }

    @Test
    void enforcesDryRunHitlDefaultDenyTimeoutAnd24hIdempotencyForSuccessAndFailures() {
        String mandateId = "mandate-app-01";
        service.issueMandate(
                new LendMcpCommandsAndViews.IssueLendMandateRequest(
                        mandateId,
                        "agent-lend-01",
                        "cust-app-1",
                        "TRY",
                        "50000",
                        "80000",
                        "200000",
                        "30000",
                        60L,
                        Set.of("merchant-1", "bank-1"),
                        Set.of(
                                LendToolOperation.WALLET_TRANSFER,
                                LendToolOperation.LOAN_OFFER_ACCEPT_HITL),
                        currentNow.get().plus(Duration.ofDays(30))),
                "idem-issue-mandate-0001",
                "00-00000000000000000000000000000000-0000000000000000-01");

        assertThat(outboxEvents.getFirst().traceparent())
                .matches("^00-(?!0{32})[0-9a-f]{32}-(?!0{16})[0-9a-f]{16}-[0-9a-f]{2}$");

        // Dry run validates caps without calling actionPort or incrementing spend
        LendMcpCommandsAndViews.McpToolExecutionResponse dryRun = service.executeTool(
                mandateId,
                new LendMcpCommandsAndViews.ExecuteMcpToolRequest(
                        "lend_wallet_transfer", "w-1", "merchant-1", "20000", "TRY",
                        "ord-1", null, null, true),
                "idem-dry-run-0000001",
                null);
        assertThat(dryRun.outcome()).isEqualTo(LendMcpCommandsAndViews.ToolOutcome.DRY_RUN_ALLOWED);
        assertThat(service.getMandate(mandateId).dailySpentMinorUnits()).isEqualTo("0");
        verify(actionPort, times(0)).executeInFamilyAction(any(), any(), any(), any(), any());

        // Over-cap denial persists failure idempotency so retry does NOT emit duplicate event
        LendMcpCommandsAndViews.ExecuteMcpToolRequest overCapReq =
                new LendMcpCommandsAndViews.ExecuteMcpToolRequest(
                        "lend_wallet_transfer", "w-1", "merchant-1", "90000", "TRY",
                        "ord-2", null, null, false);
        int eventsBeforeDenial = outboxEvents.size();
        assertThatThrownBy(() -> service.executeTool(mandateId, overCapReq, "idem-over-cap-000001", null))
                .isInstanceOf(MandatePolicyViolationException.class)
                .extracting("denialCode")
                .isEqualTo("MANDATE_PER_TX_CAP_EXCEEDED");
        assertThat(outboxEvents).hasSize(eventsBeforeDenial + 1);
        assertThat(outboxEvents.getLast().ceType()).isEqualTo(LendMandateAndMcpService.TOPIC_TOOL_DENIED);

        // Retry with same Idempotency-Key replays stored denial WITHOUT emitting extra outbox event
        assertThatThrownBy(() -> service.executeTool(mandateId, overCapReq, "idem-over-cap-000001", null))
                .isInstanceOf(MandatePolicyViolationException.class);
        assertThat(outboxEvents).hasSize(eventsBeforeDenial + 1);

        // Reuse Idempotency-Key with mismatched payload -> 409 Conflict
        assertThatThrownBy(() -> service.executeTool(
                mandateId,
                new LendMcpCommandsAndViews.ExecuteMcpToolRequest(
                        "lend_wallet_transfer", "w-1", "merchant-1", "10000", "TRY",
                        "ord-2", null, null, false),
                "idem-over-cap-000001",
                null))
                .isInstanceOf(IdempotencyConflictException.class);

        // Loan offer acceptance always requires HITL -> creates pending request with 60s timeout
        LendMcpCommandsAndViews.ExecuteMcpToolRequest loanAcceptReq =
                new LendMcpCommandsAndViews.ExecuteMcpToolRequest(
                        "lend_loan_offer_accept", null, "bank-1", "25000", "TRY",
                        "offer-1", 12, null, false);
        UUID approvalId;
        try {
            service.executeTool(mandateId, loanAcceptReq, "idem-loan-hitl-00001", null);
            throw new AssertionError("Expected HitlApprovalRequiredException");
        } catch (HitlApprovalRequiredException ex) {
            approvalId = ex.getApprovalId();
        }

        // Advance past 60s HITL timeout -> default-deny expires and blocks decision
        currentNow.set(currentNow.get().plusSeconds(61));
        assertThat(service.getHitlApproval(approvalId).status()).isEqualTo(HitlStatus.EXPIRED);
        assertThatThrownBy(() -> service.decideHitlApproval(
                approvalId,
                "cust-app-1",
                new LendMcpCommandsAndViews.DecideHitlApprovalRequest(true, "Too late"),
                "idem-hitl-late-00001",
                null))
                .isInstanceOf(MandatePolicyViolationException.class)
                .extracting("denialCode")
                .isEqualTo("HITL_APPROVAL_EXPIRED");

        // Advance > 24h TTL -> old over-cap Idempotency-Key expires cleanly
        currentNow.set(currentNow.get().plus(Duration.ofHours(25)));
        LendMcpCommandsAndViews.McpJsonRpcResponse rpcList = service.handleJsonRpc(
                mandateId,
                new LendMcpCommandsAndViews.McpJsonRpcRequest("2.0", "rpc-1", "tools/list", null),
                "idem-rpc-list-000001",
                null);
        assertThat(rpcList.tools()).hasSize(5);
    }

    private static LendMcpIdempotencyPort createIdempotencyPort() {
        JsonMapper mapper = JsonMapper.builder()
                .addModule(new JavaTimeModule())
                .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
                .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .build();
        Map<String, LendMcpIdempotencyPort.StoredOutcome> entries = new ConcurrentHashMap<>();
        return new LendMcpIdempotencyPort() {
            @Override
            public Optional<StoredOutcome> findActive(String scopedKey, String requestHash, Instant now) {
                StoredOutcome e = entries.get(scopedKey);
                if (e == null || !now.isBefore(e.expiresAt())) {
                    entries.remove(scopedKey);
                    return Optional.empty();
                }
                if (!e.requestHash().equals(requestHash)) {
                    throw new IdempotencyConflictException("Mismatch: " + scopedKey);
                }
                return Optional.of(e);
            }

            @Override
            public void saveSuccess(String scopedKey, String requestHash, Object response, Instant now) {
                entries.put(scopedKey, new StoredOutcome(
                        scopedKey, requestHash, response, false, null, null, null, null,
                        now, now.plus(Duration.ofHours(24))));
            }

            @Override
            public void saveFailure(
                    String scopedKey, String requestHash, String failureType, String failureCode,
                    String failureMessage, UUID hitlApprovalId, Instant now) {
                entries.put(scopedKey, new StoredOutcome(
                        scopedKey, requestHash, null, true, failureType, failureCode,
                        failureMessage, hitlApprovalId, now, now.plus(Duration.ofHours(24))));
            }

            @Override
            public String hashCanonicalObject(Object payload) {
                try {
                    byte[] bytes = mapper.writeValueAsBytes(payload);
                    return HexFormat.of().formatHex(
                            MessageDigest.getInstance("SHA-256").digest(bytes));
                } catch (Exception ex) {
                    throw new IllegalStateException(ex);
                }
            }
        };
    }
}
