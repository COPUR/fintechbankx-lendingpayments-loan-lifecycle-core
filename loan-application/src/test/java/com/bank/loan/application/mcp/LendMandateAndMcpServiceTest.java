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

    private static final LendMcpCommandsAndViews.CallerPrincipal CUSTOMER =
            new LendMcpCommandsAndViews.CallerPrincipal("cust-app-1", Set.of("CUSTOMER"));
    private static final LendMcpCommandsAndViews.CallerPrincipal AGENT =
            new LendMcpCommandsAndViews.CallerPrincipal("agent-lend-01", Set.of("AGENT"));
    private static final LendMcpCommandsAndViews.CallerPrincipal BANKER =
            new LendMcpCommandsAndViews.CallerPrincipal("banker-01", Set.of("BANKER"));

    private AtomicReference<Instant> currentNow;
    private LendMandateAndMcpService service;
    private LendWalletLoanActionPort actionPort;
    private List<LendMcpOutboxMessage> outboxEvents;
    private Map<UUID, HitlApprovalRequest> approvals;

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

        approvals = new ConcurrentHashMap<>();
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

            @Override
            public Optional<HitlApprovalRequest> updateAtomically(
                    UUID approvalId,
                    java.util.function.UnaryOperator<HitlApprovalRequest> updater) {
                return Optional.ofNullable(approvals.computeIfPresent(approvalId, (k, v) -> updater.apply(v)));
            }
        };

        outboxEvents = new java.util.concurrent.CopyOnWriteArrayList<>();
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
                CUSTOMER,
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

        // Dry run validates caps without creating HITL, calling actionPort, or incrementing spend
        LendMcpCommandsAndViews.McpToolExecutionResponse dryRun = service.executeTool(
                AGENT,
                mandateId,
                new LendMcpCommandsAndViews.ExecuteMcpToolRequest(
                        "lend_wallet_transfer", "w-1", "merchant-1", "20000", "TRY",
                        "ord-1", null, null, true),
                "idem-dry-run-0000001",
                null);
        assertThat(dryRun.outcome()).isEqualTo(LendMcpCommandsAndViews.ToolOutcome.DRY_RUN_ALLOWED);
        assertThat(service.getMandate(AGENT, mandateId).dailySpentMinorUnits()).isEqualTo("0");
        verify(actionPort, times(0)).executeInFamilyAction(any(), any(), any(), any(), any());

        // Dry run on HITL-always operation ALSO must NOT create PENDING HITL or mutate spend
        int approvalsBeforeDryHitl = approvals.size();
        LendMcpCommandsAndViews.McpToolExecutionResponse dryHitl = service.executeTool(
                AGENT,
                mandateId,
                new LendMcpCommandsAndViews.ExecuteMcpToolRequest(
                        "lend_loan_offer_accept", null, "bank-1", "25000", "TRY",
                        "offer-dry", 12, null, true),
                "idem-dry-hitl-000001",
                null);
        assertThat(dryHitl.outcome()).isEqualTo(LendMcpCommandsAndViews.ToolOutcome.DRY_RUN_ALLOWED);
        assertThat(approvals).hasSize(approvalsBeforeDryHitl);

        // Over-cap denial persists failure idempotency so retry does NOT emit duplicate event
        LendMcpCommandsAndViews.ExecuteMcpToolRequest overCapReq =
                new LendMcpCommandsAndViews.ExecuteMcpToolRequest(
                        "lend_wallet_transfer", "w-1", "merchant-1", "90000", "TRY",
                        "ord-2", null, null, false);
        int eventsBeforeDenial = outboxEvents.size();
        assertThatThrownBy(() -> service.executeTool(AGENT, mandateId, overCapReq, "idem-over-cap-000001", null))
                .isInstanceOf(MandatePolicyViolationException.class)
                .extracting("denialCode")
                .isEqualTo("MANDATE_PER_TX_CAP_EXCEEDED");
        assertThat(outboxEvents).hasSize(eventsBeforeDenial + 1);
        assertThat(outboxEvents.getLast().ceType()).isEqualTo(LendMandateAndMcpService.TOPIC_TOOL_DENIED);

        // Retry with same Idempotency-Key replays stored denial WITHOUT emitting extra outbox event
        assertThatThrownBy(() -> service.executeTool(AGENT, mandateId, overCapReq, "idem-over-cap-000001", null))
                .isInstanceOf(MandatePolicyViolationException.class);
        assertThat(outboxEvents).hasSize(eventsBeforeDenial + 1);

        // Reuse Idempotency-Key with mismatched payload -> 409 Conflict
        assertThatThrownBy(() -> service.executeTool(
                AGENT,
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
            service.executeTool(AGENT, mandateId, loanAcceptReq, "idem-loan-hitl-00001", null);
            throw new AssertionError("Expected HitlApprovalRequiredException");
        } catch (HitlApprovalRequiredException ex) {
            approvalId = ex.getApprovalId();
        }
        // Retry same Idempotency-Key replays HitlApprovalRequiredException
        assertThatThrownBy(() -> service.executeTool(AGENT, mandateId, loanAcceptReq, "idem-loan-hitl-00001", null))
                .isInstanceOf(HitlApprovalRequiredException.class);

        // Advance past 60s HITL timeout -> default-deny expires and blocks decision
        currentNow.set(currentNow.get().plusSeconds(61));
        assertThat(service.getHitlApproval(CUSTOMER, approvalId).status()).isEqualTo(HitlStatus.EXPIRED);
        assertThatThrownBy(() -> service.decideHitlApproval(
                CUSTOMER,
                approvalId,
                new LendMcpCommandsAndViews.DecideHitlApprovalRequest(true, "Too late"),
                "idem-hitl-late-00001",
                null))
                .isInstanceOf(MandatePolicyViolationException.class)
                .extracting("denialCode")
                .isEqualTo("HITL_APPROVAL_EXPIRED");
        // Replay late HITL decision returns cached EXPIRED failure
        assertThatThrownBy(() -> service.decideHitlApproval(
                CUSTOMER,
                approvalId,
                new LendMcpCommandsAndViews.DecideHitlApprovalRequest(true, "Too late"),
                "idem-hitl-late-00001",
                null))
                .isInstanceOf(MandatePolicyViolationException.class)
                .extracting("denialCode")
                .isEqualTo("HITL_APPROVAL_EXPIRED");

        // Advance > 24h TTL -> old over-cap Idempotency-Key expires cleanly
        currentNow.set(currentNow.get().plus(Duration.ofHours(25)));
        LendMcpCommandsAndViews.McpJsonRpcResponse rpcList = service.handleJsonRpc(
                AGENT,
                mandateId,
                new LendMcpCommandsAndViews.McpJsonRpcRequest("2.0", "rpc-1", "tools/list", null),
                "idem-rpc-list-000001",
                null);
        assertThat(rpcList.tools()).hasSize(5);

        assertThatThrownBy(() -> service.handleJsonRpc(
                AGENT,
                mandateId,
                new LendMcpCommandsAndViews.McpJsonRpcRequest("2.0", "rpc-2", "tools/call", null),
                "idem-rpc-null-000001",
                null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void enforcesOwnershipDualControlSingleUseHitlAndAtomicConcurrentSpend() throws Exception {
        String mandateId = "mandate-app-conc-01";
        LendMcpCommandsAndViews.IssueLendMandateRequest issueReq =
                new LendMcpCommandsAndViews.IssueLendMandateRequest(
                        mandateId,
                        "agent-lend-01",
                        "cust-app-1",
                        "TRY",
                        "40000",
                        "45000",
                        "100000",
                        "35000",
                        120L,
                        Set.of("merchant-1", "bank-1"),
                        Set.of(
                                LendToolOperation.WALLET_TRANSFER,
                                LendToolOperation.LOAN_OFFER_ACCEPT_HITL),
                        currentNow.get().plus(Duration.ofDays(30)));
        // Rogue customer cannot issue for cust-app-1
        LendMcpCommandsAndViews.CallerPrincipal rogueCust =
                new LendMcpCommandsAndViews.CallerPrincipal("cust-other", Set.of("CUSTOMER"));
        LendMcpCommandsAndViews.CallerPrincipal rogueAgent =
                new LendMcpCommandsAndViews.CallerPrincipal("agent-other", Set.of("AGENT"));
        LendMcpCommandsAndViews.CallerPrincipal dualControlAgent =
                new LendMcpCommandsAndViews.CallerPrincipal("agent-lend-01", Set.of("BANKER"));

        assertThatThrownBy(() -> service.issueMandate(rogueCust, issueReq, "idem-rogue-issue-01", null))
                .isInstanceOf(MandatePolicyViolationException.class)
                .extracting("denialCode")
                .isEqualTo("CALLER_OWNERSHIP_DENIED");

        assertThat(service.issueMandate(BANKER, issueReq, "idem-conc-issue-0001", null).created()).isTrue();
        assertThat(service.issueMandate(BANKER, issueReq, "idem-conc-issue-0001", null).created()).isFalse();

        // Ownership guards on read, execute, revoke
        assertThatThrownBy(() -> service.getMandate(rogueAgent, mandateId))
                .isInstanceOf(MandatePolicyViolationException.class)
                .extracting("denialCode").isEqualTo("CALLER_OWNERSHIP_DENIED");
        assertThatThrownBy(() -> service.revokeMandate(
                rogueCust,
                mandateId,
                new LendMcpCommandsAndViews.RevokeLendMandateRequest("stolen"),
                "idem-rogue-rev-0001",
                null))
                .isInstanceOf(MandatePolicyViolationException.class)
                .extracting("denialCode").isEqualTo("CALLER_OWNERSHIP_DENIED");
        assertThatThrownBy(() -> service.executeTool(
                rogueAgent,
                mandateId,
                new LendMcpCommandsAndViews.ExecuteMcpToolRequest(
                        "lend_wallet_transfer", "w-1", "merchant-1", "10000", "TRY",
                        "ord-r", null, null, false),
                "idem-rogue-exec-0001",
                null))
                .isInstanceOf(MandatePolicyViolationException.class)
                .extracting("denialCode").isEqualTo("CALLER_OWNERSHIP_DENIED");

        // Trigger HITL and enforce dual-control + single-use CONSUMED across concurrent calls
        UUID approvalId;
        try {
            service.executeTool(
                    AGENT,
                    mandateId,
                    new LendMcpCommandsAndViews.ExecuteMcpToolRequest(
                            "lend_loan_offer_accept", null, "bank-1", "20000", "TRY",
                            "offer-c1", 12, null, false),
                    "idem-hitl-conc-req-1",
                    null);
            throw new AssertionError("Expected HitlApprovalRequiredException");
        } catch (HitlApprovalRequiredException ex) {
            approvalId = ex.getApprovalId();
        }

        assertThatThrownBy(() -> service.decideHitlApproval(
                dualControlAgent,
                approvalId,
                new LendMcpCommandsAndViews.DecideHitlApprovalRequest(true, "self-approve"),
                "idem-self-approve-01",
                null))
                .isInstanceOf(MandatePolicyViolationException.class)
                .extracting("denialCode").isEqualTo("HITL_DUAL_CONTROL_VIOLATION");
        assertThatThrownBy(() -> service.decideHitlApproval(
                rogueCust,
                approvalId,
                new LendMcpCommandsAndViews.DecideHitlApprovalRequest(true, "idor"),
                "idem-idor-approve-01",
                null))
                .isInstanceOf(MandatePolicyViolationException.class)
                .extracting("denialCode").isEqualTo("CALLER_OWNERSHIP_DENIED");

        assertThat(service.decideHitlApproval(
                CUSTOMER,
                approvalId,
                new LendMcpCommandsAndViews.DecideHitlApprovalRequest(true, "Approved"),
                "idem-cust-approve-01",
                null).status()).isEqualTo(HitlStatus.APPROVED);

        // Concurrent replay of same approved approvalId with distinct Idempotency-Keys -> strictly 1 succeeds
        LendMcpCommandsAndViews.ExecuteMcpToolRequest approvedReq =
                new LendMcpCommandsAndViews.ExecuteMcpToolRequest(
                        "lend_loan_offer_accept", null, "bank-1", "20000", "TRY",
                        "offer-c1", 12, approvalId, false);
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(4)) {
            var start = new java.util.concurrent.CountDownLatch(1);
            List<java.util.concurrent.Future<String>> futures = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                final String idem = "idem-hitl-race-0000" + i;
                futures.add(pool.submit(() -> {
                    start.await();
                    try {
                        service.executeTool(AGENT, mandateId, approvedReq, idem, null);
                        return "EXECUTED";
                    } catch (MandatePolicyViolationException ex) {
                        return ex.getDenialCode();
                    }
                }));
            }
            start.countDown();
            List<String> results = new ArrayList<>();
            for (var f : futures) {
                results.add(f.get());
            }
            assertThat(results.stream().filter("EXECUTED"::equals).count()).isEqualTo(1);
            assertThat(results.stream().filter("HITL_ALREADY_CONSUMED"::equals).count()).isEqualTo(3);
        }
        assertThat(service.getHitlApproval(CUSTOMER, approvalId).status()).isEqualTo(HitlStatus.CONSUMED);

        // Concurrent spend against remaining daily headroom (25,000 left of 45,000): 3 x 20,000 -> strictly 1 succeeds
        LendMcpCommandsAndViews.ExecuteMcpToolRequest spendReq =
                new LendMcpCommandsAndViews.ExecuteMcpToolRequest(
                        "lend_wallet_transfer", "w-1", "merchant-1", "20000", "TRY",
                        "ord-c", null, null, false);
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(3)) {
            var start = new java.util.concurrent.CountDownLatch(1);
            List<java.util.concurrent.Future<String>> futures = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                final String idem = "idem-cap-race-00000" + i;
                futures.add(pool.submit(() -> {
                    start.await();
                    try {
                        service.executeTool(AGENT, mandateId, spendReq, idem, null);
                        return "EXECUTED";
                    } catch (MandatePolicyViolationException ex) {
                        return ex.getDenialCode();
                    }
                }));
            }
            start.countDown();
            List<String> results = new ArrayList<>();
            for (var f : futures) {
                results.add(f.get());
            }
            assertThat(results.stream().filter("EXECUTED"::equals).count()).isEqualTo(1);
            assertThat(results.stream().filter("MANDATE_DAILY_CAP_EXCEEDED"::equals).count()).isEqualTo(2);
        }
        assertThat(service.getMandate(CUSTOMER, mandateId).dailySpentMinorUnits()).isEqualTo("40000");

        // Revoke + replay revoke
        LendMcpCommandsAndViews.RevokeLendMandateRequest revReq =
                new LendMcpCommandsAndViews.RevokeLendMandateRequest("Session complete");
        assertThat(service.revokeMandate(CUSTOMER, mandateId, revReq, "idem-rev-conc-00001", null).revoked())
                .isTrue();
        assertThat(service.revokeMandate(CUSTOMER, mandateId, revReq, "idem-rev-conc-00001", null).revoked())
                .isTrue();

        // CallerPrincipal helper branches
        assertThatThrownBy(() -> new LendMcpCommandsAndViews.CallerPrincipal(" ", Set.of("AGENT")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new LendMcpCommandsAndViews.CallerPrincipal("u1", Set.of()))
                .isInstanceOf(IllegalArgumentException.class);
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
