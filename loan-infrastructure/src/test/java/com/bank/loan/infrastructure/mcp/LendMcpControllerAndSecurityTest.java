package com.bank.loan.infrastructure.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bank.loan.application.CustomerCreditService;
import com.bank.loan.application.LoanManagementService;
import com.bank.loan.application.mcp.LendMandateAndMcpService;
import com.bank.loan.application.mcp.LendMcpCommandsAndViews;
import com.bank.loan.application.mcp.LendMcpOutboxMessage;
import com.bank.loan.application.wallet.OpenWalletCommand;
import com.bank.loan.application.wallet.TopUpWalletCommand;
import com.bank.loan.application.wallet.WalletLedgerService;
import com.bank.loan.application.wallet.WalletView;
import com.bank.loan.domain.Loan;
import com.bank.loan.domain.LoanId;
import com.bank.loan.domain.LoanRepository;
import com.bank.loan.domain.LoanStatus;
import com.bank.loan.domain.mandate.HitlStatus;
import com.bank.loan.domain.mandate.LendAgentMandate;
import com.bank.loan.domain.mandate.LendToolOperation;
import com.bank.loan.domain.mandate.MandatePolicyViolationException;
import com.bank.loan.domain.wallet.KycLevel;
import com.bank.loan.domain.wallet.TopUpRail;
import com.bank.loan.domain.wallet.WalletRepository;
import com.bank.shared.kernel.domain.CustomerId;
import com.bank.shared.kernel.domain.Money;
import com.bank.loan.infrastructure.wallet.InMemoryWalletIdempotencyStore;
import com.bank.loan.infrastructure.wallet.InMemoryWalletLedgerRepository;
import com.bank.loan.infrastructure.wallet.InMemoryWalletMandatePolicy;
import com.bank.loan.infrastructure.wallet.KafkaWalletOutboxAdapter;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Base64;
import java.util.Currency;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import org.springframework.security.core.context.SecurityContextHolder;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.yaml.snakeyaml.Yaml;

@SpringJUnitWebConfig(classes = LendMcpControllerAndSecurityTest.TestConfig.class)
class LendMcpControllerAndSecurityTest {

    private static final String BASE_URL = "http://localhost";
    private static final Instant FIXED_NOW = Instant.parse("2026-12-05T10:00:00Z");
    private static final String TRACEPARENT = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
    private static final String NON_ZERO_TRACEPARENT =
            "^00-(?!0{32})[0-9a-f]{32}-(?!0{16})[0-9a-f]{16}-[0-9a-f]{2}$";

    private static final RSAKey RSA_AUTH_KEY = generateRsaKey();
    private static final ECKey EC_DPOP_KEY = generateEcKey();

    @Autowired
    private WebApplicationContext webApplicationContext;

    @Autowired
    private KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    private KafkaLendMcpOutboxAdapter outboxAdapter;

    @Autowired
    private WalletLedgerService walletLedgerService;

    @Autowired
    private LendMcpSecurityConfig.InMemoryLendTransactionManager transactionManager;

    private MockMvc mockMvc;
    private final ObjectMapper mapper = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        clearInvocations(kafkaTemplate);
        when(kafkaTemplate.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.completedFuture(null));
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
                .apply(SecurityMockMvcConfigurers.springSecurity())
                .build();
    }

    @Test
    void endToEndMandateMcpToolsHitlSplitCheckoutRevocationAndStrictAsyncApiOutbox() throws Exception {
        WalletView wallet = walletLedgerService.openWallet(
                new OpenWalletCommand("cust-mcp-01", KycLevel.VERIFIED, "TRY"),
                "idem-open-wallet-001",
                TRACEPARENT,
                null);
        walletLedgerService.topUpWallet(
                wallet.walletId(),
                new TopUpWalletCommand(100_000L, "TRY", TopUpRail.CARD, "card-src-1"),
                "idem-topup-wallet-01",
                TRACEPARENT,
                null);

        String bankerToken = mintRsaToken("banker-1", List.of("BANKER"), EC_DPOP_KEY);
        String agentToken = mintRsaToken("agent-lend-1", List.of("AGENT"), EC_DPOP_KEY);
        String customerToken = mintRsaToken("cust-mcp-01", List.of("CUSTOMER"), EC_DPOP_KEY);

        String mandateId = "mandate-mcp-" + UUID.randomUUID().toString().substring(0, 8);
        String mandatePath = "/api/v1/lend/mcp/mandates";
        String issueBody = mapper.writeValueAsString(Map.ofEntries(
                Map.entry("mandateId", mandateId),
                Map.entry("agentId", "agent-lend-1"),
                Map.entry("customerRef", "cust-mcp-01"),
                Map.entry("currency", "TRY"),
                Map.entry("perTxCapMinorUnits", "250000"),
                Map.entry("dailyCapMinorUnits", "400000"),
                Map.entry("monthlyCapMinorUnits", "1000000"),
                Map.entry("hitlApprovalThresholdMinorUnits", "40000"),
                Map.entry("hitlTimeoutSeconds", 300),
                Map.entry("allowedCounterparties", List.of("merchant-hepsi-1", "bank-partner-1")),
                Map.entry("allowedOperations", List.of(
                        "WALLET_TRANSFER",
                        "WALLET_SPLIT_CHECKOUT",
                        "LOAN_OFFER_QUOTE",
                        "LOAN_OFFER_ACCEPT_HITL",
                        "LOAN_UNDERWRITING_EVALUATE")),
                Map.entry("expiresAt", FIXED_NOW.plusSeconds(86400).toString())));

        // 1. Issue mandate -> 201 Created, replay -> 200 OK, and GET /mandates/{id} -> 200 OK
        String issueIdemKey = "idem-issue-mandate-1001";
        mockMvc.perform(post(mandatePath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Idempotency-Key", issueIdemKey)
                        .header("Authorization", "DPoP " + bankerToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "POST", BASE_URL + mandatePath, bankerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(issueBody))
                .andExpect(status().isCreated())
                .andExpect(header().exists("Location"))
                .andExpect(jsonPath("$.mandateId").value(mandateId))
                .andExpect(jsonPath("$.revoked").value(false));

        mockMvc.perform(post(mandatePath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Idempotency-Key", issueIdemKey)
                        .header("Authorization", "DPoP " + bankerToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "POST", BASE_URL + mandatePath, bankerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(issueBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mandateId").value(mandateId));

        String getMandatePath = mandatePath + "/" + mandateId;
        mockMvc.perform(get(getMandatePath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Authorization", "DPoP " + agentToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "GET", BASE_URL + getMandatePath, agentToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mandateId").value(mandateId));

        String missingMandatePath = mandatePath + "/non-existent-mandate";
        mockMvc.perform(get(missingMandatePath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Authorization", "DPoP " + agentToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "GET", BASE_URL + missingMandatePath, agentToken)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));

        // 2. List MCP tools via REST and JSON-RPC 2.0
        String toolsPath = "/api/v1/lend/mcp/tools";
        mockMvc.perform(get(toolsPath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Authorization", "DPoP " + agentToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "GET", BASE_URL + toolsPath, agentToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(5));

        String rpcPath = "/api/v1/lend/mcp/rpc";
        mockMvc.perform(post(rpcPath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Authorization", "DPoP " + agentToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "POST", BASE_URL + rpcPath, agentToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jsonrpc\":\"2.0\",\"id\":\"rpc-1\",\"method\":\"tools/list\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tools.length()").value(5));

        // 3. Guarded split-tender checkout via MCP RPC -> executes against in-family WalletLedgerService
        String rpcCallBody = mapper.writeValueAsString(Map.of(
                "jsonrpc", "2.0",
                "id", "rpc-2",
                "method", "tools/call",
                "params", Map.of(
                        "toolName", "lend_wallet_split_checkout",
                        "walletId", wallet.walletId(),
                        "counterpartyId", "merchant-hepsi-1",
                        "amountMinorUnits", "30000",
                        "currency", "TRY",
                        "referenceId", "order-mcp-1",
                        "dryRun", false)));
        mockMvc.perform(post(rpcPath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Idempotency-Key", "idem-rpc-checkout-1001")
                        .header("X-Agent-Mandate-ID", mandateId)
                        .header("traceparent", TRACEPARENT)
                        .header("Authorization", "DPoP " + agentToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "POST", BASE_URL + rpcPath, agentToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rpcCallBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.execution.outcome").value("EXECUTED"))
                .andExpect(jsonPath("$.execution.referenceResult").value(org.hamcrest.Matchers.containsString("debited=30000")));

        assertThat(walletLedgerService.getWallet(wallet.walletId()).balanceMinorUnits()).isEqualTo(70_000L);

        // 4. Loan offer accept triggers HITL challenge -> 403 HITL_APPROVAL_REQUIRED with approvalId
        String execPath = "/api/v1/lend/mcp/tools/execute";
        String loanAcceptBody = mapper.writeValueAsString(Map.of(
                "toolName", "lend_loan_offer_accept",
                "counterpartyId", "bank-partner-1",
                "amountMinorUnits", "150000",
                "currency", "TRY",
                "referenceId", "offer-mcp-99",
                "termMonths", 12,
                "dryRun", false));
        MvcResult hitlChallenge = mockMvc.perform(post(execPath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Idempotency-Key", "idem-hitl-challenge-01")
                        .header("X-Agent-Mandate-ID", mandateId)
                        .header("Authorization", "DPoP " + agentToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "POST", BASE_URL + execPath, agentToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loanAcceptBody))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("HITL_APPROVAL_REQUIRED"))
                .andReturn();
        String approvalId = mapper.readTree(hitlChallenge.getResponse().getContentAsString())
                .get("hitlApprovalId").asText();

        // Customer checks GET HITL approval and approves challenge
        String hitlGetPath = "/api/v1/lend/mcp/hitl-approvals/" + approvalId;
        mockMvc.perform(get(hitlGetPath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Authorization", "DPoP " + customerToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "GET", BASE_URL + hitlGetPath, customerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING"));

        // Loan offer quote & underwriting check & direct ledger transfer tools via REST
        mockMvc.perform(post(execPath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Idempotency-Key", "idem-loan-quote-00001")
                        .header("X-Agent-Mandate-ID", mandateId)
                        .header("Authorization", "DPoP " + agentToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "POST", BASE_URL + execPath, agentToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "toolName", "lend_loan_offer_quote",
                                "counterpartyId", "bank-partner-1",
                                "amountMinorUnits", "1000",
                                "currency", "TRY",
                                "termMonths", 12,
                                "dryRun", false))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.referenceResult").value(org.hamcrest.Matchers.containsString("quoteRef=")));

        mockMvc.perform(post(execPath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Idempotency-Key", "idem-underwrite-00001")
                        .header("X-Agent-Mandate-ID", mandateId)
                        .header("Authorization", "DPoP " + agentToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "POST", BASE_URL + execPath, agentToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "toolName", "lend_loan_underwriting_check",
                                "counterpartyId", "bank-partner-1",
                                "amountMinorUnits", "1000",
                                "currency", "TRY",
                                "dryRun", false))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.referenceResult").value(org.hamcrest.Matchers.containsString("ELIGIBLE")));

        mockMvc.perform(post(execPath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Idempotency-Key", "idem-wallet-xfer-0001")
                        .header("X-Agent-Mandate-ID", mandateId)
                        .header("Authorization", "DPoP " + agentToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "POST", BASE_URL + execPath, agentToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "toolName", "lend_wallet_transfer",
                                "walletId", wallet.walletId(),
                                "counterpartyId", "merchant-hepsi-1",
                                "amountMinorUnits", "500",
                                "currency", "TRY",
                                "dryRun", false))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.referenceResult").value(org.hamcrest.Matchers.containsString("debited=500")));
        assertThat(walletLedgerService.getWallet(wallet.walletId()).balanceMinorUnits()).isEqualTo(69_500L);

        String decidePath = "/api/v1/lend/mcp/hitl-approvals/" + approvalId + "/decide";
        mockMvc.perform(post(decidePath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Idempotency-Key", "idem-hitl-decide-0001")
                        .header("Authorization", "DPoP " + customerToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "POST", BASE_URL + decidePath, customerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"approved\":true,\"comment\":\"Approved APR\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"));

        // Agent executes with approved hitlApprovalId -> 200 EXECUTED via real LoanManagementService
        String approvedLoanBody = mapper.writeValueAsString(Map.of(
                "toolName", "lend_loan_offer_accept",
                "counterpartyId", "bank-partner-1",
                "amountMinorUnits", "150000",
                "currency", "TRY",
                "referenceId", "offer-mcp-99",
                "termMonths", 12,
                "hitlApprovalId", approvalId,
                "dryRun", false));
        mockMvc.perform(post(execPath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Idempotency-Key", "idem-hitl-execute-0001")
                        .header("X-Agent-Mandate-ID", mandateId)
                        .header("Authorization", "DPoP " + agentToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "POST", BASE_URL + execPath, agentToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(approvedLoanBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("EXECUTED"))
                .andExpect(jsonPath("$.referenceResult").value(org.hamcrest.Matchers.containsString("loanId=")));

        // HITL is now CONSUMED and cannot be replayed with a fresh Idempotency-Key
        mockMvc.perform(get(hitlGetPath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Authorization", "DPoP " + customerToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "GET", BASE_URL + hitlGetPath, customerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CONSUMED"));

        mockMvc.perform(post(execPath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Idempotency-Key", "idem-hitl-replay-0002")
                        .header("X-Agent-Mandate-ID", mandateId)
                        .header("Authorization", "DPoP " + agentToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "POST", BASE_URL + execPath, agentToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(approvedLoanBody))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HITL_ALREADY_CONSUMED"));

        // 5. Over-cap denial persists without rollback and replays idempotently
        String overCapBody = mapper.writeValueAsString(Map.of(
                "toolName", "lend_loan_offer_quote",
                "counterpartyId", "bank-partner-1",
                "amountMinorUnits", "999999",
                "currency", "TRY",
                "dryRun", false));
        String denyIdemKey = "idem-deny-persist-0001";
        long rollbacksBefore = transactionManager.getRollbackCount();
        int eventsBefore = outboxAdapter.snapshot().size();
        mockMvc.perform(post(execPath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Idempotency-Key", denyIdemKey)
                        .header("X-Agent-Mandate-ID", mandateId)
                        .header("Authorization", "DPoP " + agentToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "POST", BASE_URL + execPath, agentToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(overCapBody))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MANDATE_PER_TX_CAP_EXCEEDED"));
        assertThat(transactionManager.getRollbackCount()).isEqualTo(rollbacksBefore);
        assertThat(outboxAdapter.snapshot().size()).isEqualTo(eventsBefore + 1);

        // Retry replays 403 without duplicate outbox event
        mockMvc.perform(post(execPath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Idempotency-Key", denyIdemKey)
                        .header("X-Agent-Mandate-ID", mandateId)
                        .header("Authorization", "DPoP " + agentToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "POST", BASE_URL + execPath, agentToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(overCapBody))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MANDATE_PER_TX_CAP_EXCEEDED"));
        assertThat(outboxAdapter.snapshot().size()).isEqualTo(eventsBefore + 1);

        // 6. Revoke mandate and verify immediate denial
        String revokePath = "/api/v1/lend/mcp/mandates/" + mandateId + "/revoke";
        mockMvc.perform(post(revokePath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Idempotency-Key", "idem-revoke-mandate-01")
                        .header("Authorization", "DPoP " + customerToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "POST", BASE_URL + revokePath, customerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Customer ended agent session\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revoked").value(true));

        mockMvc.perform(post(execPath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Idempotency-Key", "idem-after-revoke-0001")
                        .header("X-Agent-Mandate-ID", mandateId)
                        .header("Authorization", "DPoP " + agentToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "POST", BASE_URL + execPath, agentToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "toolName", "lend_loan_offer_quote",
                                "counterpartyId", "bank-partner-1",
                                "amountMinorUnits", "1000",
                                "currency", "TRY",
                                "dryRun", true))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MANDATE_REVOKED"));

        // 7. Validate EVERY outbox message against AsyncAPI 3.0.0 YAML schemas + CloudEvents headers
        List<LendMcpOutboxMessage> events = outboxAdapter.snapshot();
        assertThat(events).extracting(LendMcpOutboxMessage::ceType).contains(
                LendMandateAndMcpService.TOPIC_MANDATE_CREATED,
                LendMandateAndMcpService.TOPIC_TOOL_EXECUTED,
                LendMandateAndMcpService.TOPIC_HITL_REQUESTED,
                LendMandateAndMcpService.TOPIC_HITL_DECIDED,
                LendMandateAndMcpService.TOPIC_TOOL_DENIED,
                LendMandateAndMcpService.TOPIC_MANDATE_REVOKED);
        assertThat(events).allSatisfy(evt -> assertThat(evt.published()).isTrue());

        Map<String, Map<String, Object>> schemas = loadAsyncApiPayloadSchemas();
        for (LendMcpOutboxMessage evt : events) {
            assertThat(evt.traceparent()).matches(NON_ZERO_TRACEPARENT);
            assertThat(evt.mandateId()).isNotBlank();
            Map<String, Object> payload = mapper.readValue(evt.payloadJson(), new TypeReference<>() { });
            assertPayloadMatchesSchema(evt.ceType(), payload, schemas.get(evt.ceType()));
        }

        @SuppressWarnings("unchecked")
        ArgumentCaptor<ProducerRecord<String, String>> captor = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafkaTemplate, atLeastOnce()).send(captor.capture());
        ProducerRecord<String, String> sent = captor.getValue();
        assertThat(new String(sent.headers().lastHeader("ce_specversion").value(), StandardCharsets.UTF_8))
                .isEqualTo("1.0");
        assertThat(new String(sent.headers().lastHeader("traceparent").value(), StandardCharsets.UTF_8))
                .matches(NON_ZERO_TRACEPARENT);
        assertThat(new String(sent.headers().lastHeader("mandateid").value(), StandardCharsets.UTF_8))
                .isEqualTo(mandateId);
    }

    @Test
    void enforcesCwe347JwtAlgAllowListDpopThumbprintReplayAndRbac() throws Exception {
        String toolsPath = "/api/v1/lend/mcp/tools";
        String mandatePath = "/api/v1/lend/mcp/mandates";

        // 1. Missing X-FAPI-Interaction-ID -> 400
        mockMvc.perform(get(toolsPath))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_FAPI_INTERACTION_ID"));

        // 2. Missing Authorization -> 401
        mockMvc.perform(get(toolsPath).header("X-FAPI-Interaction-ID", UUID.randomUUID().toString()))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "DPoP algs=\"ES256 RS256\""));

        // 3. CWE-347 HS256 symmetric algorithm-confusion token -> 401
        byte[] pubBytes = RSA_AUTH_KEY.toPublicJWK().toJSONString().getBytes(StandardCharsets.UTF_8);
        byte[] hmac = MessageDigest.getInstance("SHA-256").digest(pubBytes);
        SignedJWT hsToken = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.HS256).keyID(RSA_AUTH_KEY.getKeyID()).build(),
                new JWTClaimsSet.Builder()
                        .subject("attacker")
                        .claim("roles", List.of("ADMIN"))
                        .claim("cnf", Map.of("jkt", EC_DPOP_KEY.computeThumbprint().toString()))
                        .expirationTime(Date.from(FIXED_NOW.plusSeconds(300)))
                        .build());
        hsToken.sign(new MACSigner(hmac));
        mockMvc.perform(get(toolsPath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Authorization", "DPoP " + hsToken.serialize())
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "GET", BASE_URL + toolsPath, hsToken.serialize())))
                .andExpect(status().isUnauthorized());

        // 4. DPoP thumbprint mismatch -> 401
        String agentToken = mintRsaToken("agent-1", List.of("AGENT"), EC_DPOP_KEY);
        ECKey wrongDpopKey = generateEcKey();
        mockMvc.perform(get(toolsPath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Authorization", "DPoP " + agentToken)
                        .header("DPoP", mintEcDpop(wrongDpopKey, "GET", BASE_URL + toolsPath, agentToken)))
                .andExpect(status().isUnauthorized());

        // 5. DPoP jti replay -> 401 on second use
        String replayedProof = mintEcDpop(EC_DPOP_KEY, "GET", BASE_URL + toolsPath, agentToken);
        mockMvc.perform(get(toolsPath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Authorization", "DPoP " + agentToken)
                        .header("DPoP", replayedProof))
                .andExpect(status().isOk());
        mockMvc.perform(get(toolsPath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Authorization", "DPoP " + agentToken)
                        .header("DPoP", replayedProof))
                .andExpect(status().isUnauthorized());

        // 6. RBAC: AGENT cannot issue mandates -> 403 FORBIDDEN
        mockMvc.perform(post(mandatePath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Idempotency-Key", "idem-agent-rbac-0001")
                        .header("Authorization", "DPoP " + agentToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "POST", BASE_URL + mandatePath, agentToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.ofEntries(
                                Map.entry("mandateId", "m-unauth-1"),
                                Map.entry("agentId", "agent-1"),
                                Map.entry("customerRef", "cust-1"),
                                Map.entry("currency", "TRY"),
                                Map.entry("perTxCapMinorUnits", "100"),
                                Map.entry("dailyCapMinorUnits", "100"),
                                Map.entry("monthlyCapMinorUnits", "100"),
                                Map.entry("hitlApprovalThresholdMinorUnits", "100"),
                                Map.entry("hitlTimeoutSeconds", 60),
                                Map.entry("allowedCounterparties", List.of("m1")),
                                Map.entry("allowedOperations", List.of("WALLET_TRANSFER")),
                                Map.entry("expiresAt", FIXED_NOW.plusSeconds(3600).toString())))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        // 7. Verifier unit coverage for ES256 tokens, expired tokens, wrong htm/htu/ath, and private JWK guard
        ECKey ecAuthKey = new ECKeyGenerator(Curve.P_256).keyID("auth-ec-direct").generate();
        LendMcpAuthJwkRegistry registry = new LendMcpAuthJwkRegistry(
                webApplicationContext.getBeanProvider(RSAPublicKey.class),
                webApplicationContext.getBeanProvider(ECPublicKey.class));
        assertThatThrownBy(() -> registry.registerPublicKey(ecAuthKey))
                .isInstanceOf(IllegalArgumentException.class);
        registry.clear();
        registry.registerPublicKey(ecAuthKey.toPublicJWK());

        LendMcpJwtAndDpopVerifier directVerifier = new LendMcpJwtAndDpopVerifier(
                registry, Clock.fixed(FIXED_NOW, ZoneOffset.UTC));
        SignedJWT ecJwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.ES256).keyID("auth-ec-direct").build(),
                new JWTClaimsSet.Builder()
                        .issuer(LendMcpJwtAndDpopVerifier.DEFAULT_EXPECTED_ISSUER)
                        .audience(LendMcpJwtAndDpopVerifier.DEFAULT_EXPECTED_AUDIENCE)
                        .subject("ec-agent")
                        .issueTime(Date.from(FIXED_NOW))
                        .expirationTime(Date.from(FIXED_NOW.plusSeconds(300)))
                        .claim("role", "AGENT")
                        .claim("cnf", Map.of("jkt", EC_DPOP_KEY.computeThumbprint().toString()))
                        .build());
        ecJwt.sign(new ECDSASigner(ecAuthKey));
        String ecToken = ecJwt.serialize();
        MockHttpServletRequest req = new MockHttpServletRequest("GET", toolsPath);
        req.setScheme("http");
        req.setServerName("localhost");
        req.setServerPort(80);
        assertThat(directVerifier.verify(
                req,
                "DPoP " + ecToken,
                mintEcDpop(EC_DPOP_KEY, "GET", BASE_URL + toolsPath, ecToken)).subject())
                .isEqualTo("ec-agent");
        assertThatThrownBy(() -> directVerifier.verify(
                req, "DPoP " + ecToken, mintEcDpop(EC_DPOP_KEY, "POST", BASE_URL + toolsPath, ecToken)))
                .hasMessageContaining("htm");
        assertThatThrownBy(() -> directVerifier.verify(
                req, "DPoP " + ecToken, mintEcDpop(EC_DPOP_KEY, "GET", BASE_URL + "/other", ecToken)))
                .hasMessageContaining("htu");
        assertThatThrownBy(() -> directVerifier.verify(
                req, "DPoP " + ecToken, mintEcDpop(EC_DPOP_KEY, "GET", BASE_URL + toolsPath + "?q=1", ecToken)))
                .hasMessageContaining("htu");
        assertThatThrownBy(() -> directVerifier.verify(
                req, "DPoP " + ecToken, mintEcDpop(EC_DPOP_KEY, "GET", BASE_URL + toolsPath + "#frag", ecToken)))
                .hasMessageContaining("htu");
        assertThatThrownBy(() -> directVerifier.verify(
                req, "DPoP " + ecToken, mintEcDpop(EC_DPOP_KEY, "GET", "http://user@localhost" + toolsPath, ecToken)))
                .hasMessageContaining("htu");
        assertThatThrownBy(() -> directVerifier.verify(
                req, "DPoP " + ecToken, mintEcDpop(EC_DPOP_KEY, "GET", BASE_URL + toolsPath, "other-token")))
                .hasMessageContaining("ath");

        // Wrong iss / aud / unknown kid must fail closed
        SignedJWT wrongIssJwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.ES256).keyID("auth-ec-direct").build(),
                new JWTClaimsSet.Builder()
                        .issuer("https://evil.example")
                        .audience(LendMcpJwtAndDpopVerifier.DEFAULT_EXPECTED_AUDIENCE)
                        .subject("ec-agent")
                        .expirationTime(Date.from(FIXED_NOW.plusSeconds(300)))
                        .claim("role", "AGENT")
                        .claim("cnf", Map.of("jkt", EC_DPOP_KEY.computeThumbprint().toString()))
                        .build());
        wrongIssJwt.sign(new ECDSASigner(ecAuthKey));
        assertThatThrownBy(() -> directVerifier.verify(
                req, "DPoP " + wrongIssJwt.serialize(),
                mintEcDpop(EC_DPOP_KEY, "GET", BASE_URL + toolsPath, wrongIssJwt.serialize())))
                .hasMessageContaining("iss");

        SignedJWT wrongAudJwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.ES256).keyID("auth-ec-direct").build(),
                new JWTClaimsSet.Builder()
                        .issuer(LendMcpJwtAndDpopVerifier.DEFAULT_EXPECTED_ISSUER)
                        .audience("other-api")
                        .subject("ec-agent")
                        .expirationTime(Date.from(FIXED_NOW.plusSeconds(300)))
                        .claim("role", "AGENT")
                        .claim("cnf", Map.of("jkt", EC_DPOP_KEY.computeThumbprint().toString()))
                        .build());
        wrongAudJwt.sign(new ECDSASigner(ecAuthKey));
        assertThatThrownBy(() -> directVerifier.verify(
                req, "DPoP " + wrongAudJwt.serialize(),
                mintEcDpop(EC_DPOP_KEY, "GET", BASE_URL + toolsPath, wrongAudJwt.serialize())))
                .hasMessageContaining("aud");

        // Registry with kid == null key must NOT satisfy non-blank unknown kid lookup
        LendMcpAuthJwkRegistry strictRegistry = new LendMcpAuthJwkRegistry(
                webApplicationContext.getBeanProvider(RSAPublicKey.class),
                webApplicationContext.getBeanProvider(ECPublicKey.class));
        strictRegistry.clear();
        strictRegistry.registerPublicKey(new ECKey.Builder(Curve.P_256, ecAuthKey.toECPublicKey()).build());
        assertThat(strictRegistry.findCandidates("unknown-kid")).isEmpty();

        // Bounded seenDpopJtis eviction preserves capacity=2
        LendMcpJwtAndDpopVerifier smallCacheVerifier = new LendMcpJwtAndDpopVerifier(
                registry,
                Clock.fixed(FIXED_NOW, ZoneOffset.UTC),
                LendMcpJwtAndDpopVerifier.DEFAULT_EXPECTED_ISSUER,
                LendMcpJwtAndDpopVerifier.DEFAULT_EXPECTED_AUDIENCE,
                2);
        for (int i = 0; i < 4; i++) {
            smallCacheVerifier.verify(
                    req,
                    "DPoP " + ecToken,
                    mintEcDpop(EC_DPOP_KEY, "GET", BASE_URL + toolsPath, ecToken));
        }

        // SecurityContextHolder must always be cleared after HTTP filter completes
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void enforcesOwnershipStrictDtoRejectionFailClosedWalletLoanAndInsufficientCredit422() throws Exception {
        WalletView victimWallet = walletLedgerService.openWallet(
                new OpenWalletCommand("cust-victim-02", KycLevel.VERIFIED, "TRY"),
                "idem-open-wallet-victim-02",
                TRACEPARENT,
                null);
        walletLedgerService.topUpWallet(
                victimWallet.walletId(),
                new TopUpWalletCommand(200_000L, "TRY", TopUpRail.CARD, "card-src-v"),
                "idem-topup-wallet-victim-02",
                TRACEPARENT,
                null);

        String ownerToken = mintRsaToken("cust-owner-01", List.of("CUSTOMER"), EC_DPOP_KEY);
        String agentToken = mintRsaToken("agent-owner-01", List.of("AGENT"), EC_DPOP_KEY);
        String rogueAgentToken = mintRsaToken("agent-rogue-99", List.of("AGENT"), EC_DPOP_KEY);
        String rogueCustomerToken = mintRsaToken("cust-rogue-99", List.of("CUSTOMER"), EC_DPOP_KEY);
        String lowCreditCustomerToken = mintRsaToken("cust-low-credit", List.of("CUSTOMER"), EC_DPOP_KEY);
        String selfApproveBanker = mintRsaToken("agent-owner-01", List.of("BANKER"), EC_DPOP_KEY);

        String mandatePath = "/api/v1/lend/mcp/mandates";
        String execPath = "/api/v1/lend/mcp/tools/execute";

        // 1. Unknown JSON property & zero amount & malformed JSON -> 400 INVALID_REQUEST
        mockMvc.perform(post(mandatePath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Idempotency-Key", "idem-unknown-prop-01")
                        .header("Authorization", "DPoP " + ownerToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "POST", BASE_URL + mandatePath, ownerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.ofEntries(
                                Map.entry("mandateId", "mandate-sec-1"),
                                Map.entry("agentId", "agent-owner-01"),
                                Map.entry("customerRef", "cust-owner-01"),
                                Map.entry("currency", "TRY"),
                                Map.entry("perTxCapMinorUnits", "200000"),
                                Map.entry("dailyCapMinorUnits", "400000"),
                                Map.entry("monthlyCapMinorUnits", "800000"),
                                Map.entry("hitlApprovalThresholdMinorUnits", "50000"),
                                Map.entry("hitlTimeoutSeconds", 120),
                                Map.entry("allowedCounterparties", List.of("merchant-hepsi-1")),
                                Map.entry("allowedOperations", List.of("WALLET_TRANSFER")),
                                Map.entry("expiresAt", FIXED_NOW.plusSeconds(3600).toString()),
                                Map.entry("unexpectedField", "hack")))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        mockMvc.perform(post(mandatePath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Idempotency-Key", "idem-malformed-json-01")
                        .header("Authorization", "DPoP " + ownerToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "POST", BASE_URL + mandatePath, ownerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{broken-json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        // Customer rogue cannot issue mandate for cust-owner-01 -> 403 CALLER_OWNERSHIP_DENIED
        String validMandateBody = mapper.writeValueAsString(Map.ofEntries(
                Map.entry("mandateId", "mandate-own-01"),
                Map.entry("agentId", "agent-owner-01"),
                Map.entry("customerRef", "cust-owner-01"),
                Map.entry("currency", "TRY"),
                Map.entry("perTxCapMinorUnits", "200000"),
                Map.entry("dailyCapMinorUnits", "400000"),
                Map.entry("monthlyCapMinorUnits", "800000"),
                Map.entry("hitlApprovalThresholdMinorUnits", "50000"),
                Map.entry("hitlTimeoutSeconds", 120),
                Map.entry("allowedCounterparties", List.of("merchant-hepsi-1", "bank-partner-1")),
                Map.entry("allowedOperations", List.of("WALLET_TRANSFER", "LOAN_OFFER_ACCEPT_HITL")),
                Map.entry("expiresAt", FIXED_NOW.plusSeconds(3600).toString())));

        mockMvc.perform(post(mandatePath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Idempotency-Key", "idem-rogue-cust-issue-1")
                        .header("Authorization", "DPoP " + rogueCustomerToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "POST", BASE_URL + mandatePath, rogueCustomerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validMandateBody))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CALLER_OWNERSHIP_DENIED"));

        mockMvc.perform(post(mandatePath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Idempotency-Key", "idem-owner-cust-issue-1")
                        .header("Authorization", "DPoP " + ownerToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "POST", BASE_URL + mandatePath, ownerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validMandateBody))
                .andExpect(status().isCreated());

        // Rogue agent cannot read or execute mandate-own-01 -> 403 CALLER_OWNERSHIP_DENIED
        mockMvc.perform(post(execPath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Idempotency-Key", "idem-rogue-agent-exec-1")
                        .header("X-Agent-Mandate-ID", "mandate-own-01")
                        .header("Authorization", "DPoP " + rogueAgentToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "POST", BASE_URL + execPath, rogueAgentToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "toolName", "lend_wallet_transfer",
                                "walletId", victimWallet.walletId(),
                                "counterpartyId", "merchant-hepsi-1",
                                "amountMinorUnits", "500",
                                "currency", "TRY",
                                "dryRun", false))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CALLER_OWNERSHIP_DENIED"));

        // Zero amount fails validation 400; blank walletId fails closed 400; cross-customer wallet fails 403
        mockMvc.perform(post(execPath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Idempotency-Key", "idem-zero-amount-0001")
                        .header("X-Agent-Mandate-ID", "mandate-own-01")
                        .header("Authorization", "DPoP " + agentToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "POST", BASE_URL + execPath, agentToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "toolName", "lend_wallet_transfer",
                                "walletId", victimWallet.walletId(),
                                "counterpartyId", "merchant-hepsi-1",
                                "amountMinorUnits", "0",
                                "currency", "TRY",
                                "dryRun", false))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        mockMvc.perform(post(execPath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Idempotency-Key", "idem-missing-wallet-01")
                        .header("X-Agent-Mandate-ID", "mandate-own-01")
                        .header("Authorization", "DPoP " + agentToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "POST", BASE_URL + execPath, agentToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "toolName", "lend_wallet_transfer",
                                "counterpartyId", "merchant-hepsi-1",
                                "amountMinorUnits", "500",
                                "currency", "TRY",
                                "dryRun", false))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        mockMvc.perform(post(execPath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Idempotency-Key", "idem-victim-wallet-01")
                        .header("X-Agent-Mandate-ID", "mandate-own-01")
                        .header("Authorization", "DPoP " + agentToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "POST", BASE_URL + execPath, agentToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "toolName", "lend_wallet_transfer",
                                "walletId", victimWallet.walletId(),
                                "counterpartyId", "merchant-hepsi-1",
                                "amountMinorUnits", "500",
                                "currency", "TRY",
                                "dryRun", false))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WALLET_OWNERSHIP_MISMATCH"));

        // Non-existent wallet -> 404 NOT_FOUND
        mockMvc.perform(post(execPath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Idempotency-Key", "idem-404-wallet-0001")
                        .header("X-Agent-Mandate-ID", "mandate-own-01")
                        .header("Authorization", "DPoP " + agentToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "POST", BASE_URL + execPath, agentToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "toolName", "lend_wallet_transfer",
                                "walletId", "WAL-DOES-NOT-EXIST",
                                "counterpartyId", "merchant-hepsi-1",
                                "amountMinorUnits", "500",
                                "currency", "TRY",
                                "dryRun", false))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));

        // Dual control: agent-owner-01 cannot self-approve even with BANKER role; InsufficientCredit -> 422
        String lowCreditMandateBody = mapper.writeValueAsString(Map.ofEntries(
                Map.entry("mandateId", "mandate-low-credit-1"),
                Map.entry("agentId", "agent-owner-01"),
                Map.entry("customerRef", "cust-low-credit"),
                Map.entry("currency", "TRY"),
                Map.entry("perTxCapMinorUnits", "250000"),
                Map.entry("dailyCapMinorUnits", "500000"),
                Map.entry("monthlyCapMinorUnits", "900000"),
                Map.entry("hitlApprovalThresholdMinorUnits", "10000"),
                Map.entry("hitlTimeoutSeconds", 120),
                Map.entry("allowedCounterparties", List.of("bank-partner-1")),
                Map.entry("allowedOperations", List.of("LOAN_OFFER_ACCEPT_HITL")),
                Map.entry("expiresAt", FIXED_NOW.plusSeconds(3600).toString())));
        mockMvc.perform(post(mandatePath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Idempotency-Key", "idem-low-credit-iss-1")
                        .header("Authorization", "DPoP " + lowCreditCustomerToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "POST", BASE_URL + mandatePath, lowCreditCustomerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(lowCreditMandateBody))
                .andExpect(status().isCreated());

        MvcResult lowHitl = mockMvc.perform(post(execPath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Idempotency-Key", "idem-low-credit-req-1")
                        .header("X-Agent-Mandate-ID", "mandate-low-credit-1")
                        .header("Authorization", "DPoP " + agentToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "POST", BASE_URL + execPath, agentToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "toolName", "lend_loan_offer_accept",
                                "counterpartyId", "bank-partner-1",
                                "amountMinorUnits", "150000",
                                "currency", "TRY",
                                "termMonths", 12,
                                "dryRun", false))))
                .andExpect(status().isForbidden())
                .andReturn();
        String lowApprovalId = mapper.readTree(lowHitl.getResponse().getContentAsString())
                .get("hitlApprovalId").asText();

        String lowDecidePath = "/api/v1/lend/mcp/hitl-approvals/" + lowApprovalId + "/decide";
        mockMvc.perform(post(lowDecidePath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Idempotency-Key", "idem-low-self-app-1")
                        .header("Authorization", "DPoP " + selfApproveBanker)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "POST", BASE_URL + lowDecidePath, selfApproveBanker))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"approved\":true}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HITL_DUAL_CONTROL_VIOLATION"));

        mockMvc.perform(post(lowDecidePath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Idempotency-Key", "idem-low-cust-app-1")
                        .header("Authorization", "DPoP " + lowCreditCustomerToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "POST", BASE_URL + lowDecidePath, lowCreditCustomerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"approved\":true}"))
                .andExpect(status().isOk());

        mockMvc.perform(post(execPath)
                        .header("X-FAPI-Interaction-ID", UUID.randomUUID().toString())
                        .header("Idempotency-Key", "idem-low-exec-422-01")
                        .header("X-Agent-Mandate-ID", "mandate-low-credit-1")
                        .header("Authorization", "DPoP " + agentToken)
                        .header("DPoP", mintEcDpop(EC_DPOP_KEY, "POST", BASE_URL + execPath, agentToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "toolName", "lend_loan_offer_accept",
                                "counterpartyId", "bank-partner-1",
                                "amountMinorUnits", "150000",
                                "currency", "TRY",
                                "termMonths", 12,
                                "hitlApprovalId", lowApprovalId,
                                "dryRun", false))))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_CREDIT"));

        // Direct fail-closed adapter checks when backing services are null or amount overflows Long.MAX_VALUE
        InFamilyWalletLoanActionAdapter unconfiguredAdapter = new InFamilyWalletLoanActionAdapter(null, null);
        LendAgentMandate dummyMandate = LendAgentMandate.issue(
                "m-unconf-1", "a1", "c1", Currency.getInstance("TRY"),
                BigInteger.TEN, BigInteger.TEN, BigInteger.TEN, BigInteger.TEN, 60L,
                Set.of("cp1"), Set.of(LendToolOperation.WALLET_TRANSFER, LendToolOperation.LOAN_OFFER_ACCEPT_HITL),
                FIXED_NOW.plusSeconds(3600), FIXED_NOW);
        assertThatThrownBy(() -> unconfiguredAdapter.executeInFamilyAction(
                dummyMandate,
                LendToolOperation.WALLET_TRANSFER,
                new LendMcpCommandsAndViews.ExecuteMcpToolRequest(
                        "lend_wallet_transfer", "w-1", "cp1", "10", "TRY", null, null, null, false),
                "idem-unconf-12345678",
                TRACEPARENT))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> unconfiguredAdapter.executeInFamilyAction(
                dummyMandate,
                LendToolOperation.LOAN_OFFER_ACCEPT_HITL,
                new LendMcpCommandsAndViews.ExecuteMcpToolRequest(
                        "lend_loan_offer_accept", null, "cp1", "10", "TRY", null, 12, null, false),
                "idem-unconf-12345679",
                TRACEPARENT))
                .isInstanceOf(IllegalStateException.class);
        InFamilyWalletLoanActionAdapter walletOnlyAdapter = new InFamilyWalletLoanActionAdapter(walletLedgerService, null);
        assertThatThrownBy(() -> walletOnlyAdapter.executeInFamilyAction(
                dummyMandate,
                LendToolOperation.WALLET_TRANSFER,
                new LendMcpCommandsAndViews.ExecuteMcpToolRequest(
                        "lend_wallet_transfer", "w-1", "cp1", "99999999999999999999999999", "TRY", null, null, null, false),
                "idem-overflow-1234567",
                TRACEPARENT))
                .isInstanceOf(IllegalArgumentException.class);

        // Additional JWT/DPoP verifier negative checks & idempotency TTL cleanup
        LendMcpAuthJwkRegistry tmpReg = new LendMcpAuthJwkRegistry(
                webApplicationContext.getBeanProvider(RSAPublicKey.class),
                webApplicationContext.getBeanProvider(ECPublicKey.class));
        tmpReg.clear();
        tmpReg.registerPublicKey(RSA_AUTH_KEY.toPublicJWK());
        LendMcpJwtAndDpopVerifier v = new LendMcpJwtAndDpopVerifier(tmpReg, Clock.fixed(FIXED_NOW, ZoneOffset.UTC));
        MockHttpServletRequest getReq = new MockHttpServletRequest("GET", "/api/v1/lend/mcp/tools");
        getReq.setScheme("http");
        getReq.setServerName("localhost");
        getReq.setServerPort(80);

        String validTok = mintRsaToken("agent-owner-01", List.of("AGENT"), EC_DPOP_KEY);
        assertThatThrownBy(() -> v.verify(getReq, "Bearer " + validTok, "dpop"))
                .hasMessageContaining("DPoP scheme");
        assertThatThrownBy(() -> v.verify(getReq, "DPoP " + validTok, " "))
                .hasMessageContaining("Missing DPoP");

        SignedJWT expiredJwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(RSA_AUTH_KEY.getKeyID()).build(),
                new JWTClaimsSet.Builder()
                        .issuer(LendMcpJwtAndDpopVerifier.DEFAULT_EXPECTED_ISSUER)
                        .audience(LendMcpJwtAndDpopVerifier.DEFAULT_EXPECTED_AUDIENCE)
                        .subject("a1")
                        .expirationTime(Date.from(FIXED_NOW.minusSeconds(10)))
                        .claim("roles", List.of("AGENT"))
                        .claim("cnf", Map.of("jkt", EC_DPOP_KEY.computeThumbprint().toString()))
                        .build());
        expiredJwt.sign(new RSASSASigner(RSA_AUTH_KEY));
        assertThatThrownBy(() -> v.verify(
                getReq, "DPoP " + expiredJwt.serialize(),
                mintEcDpop(EC_DPOP_KEY, "GET", BASE_URL + "/api/v1/lend/mcp/tools", expiredJwt.serialize())))
                .hasMessageContaining("expired");

        SignedJWT noCnfJwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(RSA_AUTH_KEY.getKeyID()).build(),
                new JWTClaimsSet.Builder()
                        .issuer(LendMcpJwtAndDpopVerifier.DEFAULT_EXPECTED_ISSUER)
                        .audience(LendMcpJwtAndDpopVerifier.DEFAULT_EXPECTED_AUDIENCE)
                        .subject("a1")
                        .expirationTime(Date.from(FIXED_NOW.plusSeconds(60)))
                        .claim("roles", List.of("AGENT"))
                        .build());
        noCnfJwt.sign(new RSASSASigner(RSA_AUTH_KEY));
        assertThatThrownBy(() -> v.verify(
                getReq, "DPoP " + noCnfJwt.serialize(),
                mintEcDpop(EC_DPOP_KEY, "GET", BASE_URL + "/api/v1/lend/mcp/tools", noCnfJwt.serialize())))
                .hasMessageContaining("cnf.jkt");

        SignedJWT missingJwkDpop = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.ES256).type(new JOSEObjectType("dpop+jwt")).build(),
                new JWTClaimsSet.Builder().jwtID("j1").issueTime(Date.from(FIXED_NOW)).build());
        missingJwkDpop.sign(new ECDSASigner(EC_DPOP_KEY));
        assertThatThrownBy(() -> v.verify(getReq, "DPoP " + validTok, missingJwkDpop.serialize()))
                .hasMessageContaining("public EC or RSA JWK");

        SignedJWT noSubJwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(RSA_AUTH_KEY.getKeyID()).build(),
                new JWTClaimsSet.Builder()
                        .issuer(LendMcpJwtAndDpopVerifier.DEFAULT_EXPECTED_ISSUER)
                        .audience(LendMcpJwtAndDpopVerifier.DEFAULT_EXPECTED_AUDIENCE)
                        .expirationTime(Date.from(FIXED_NOW.plusSeconds(60)))
                        .claim("roles", List.of("AGENT"))
                        .build());
        noSubJwt.sign(new RSASSASigner(RSA_AUTH_KEY));
        assertThatThrownBy(() -> v.verify(
                getReq, "DPoP " + noSubJwt.serialize(),
                mintEcDpop(EC_DPOP_KEY, "GET", BASE_URL + "/api/v1/lend/mcp/tools", noSubJwt.serialize())))
                .hasMessageContaining("sub");

        SignedJWT noRolesJwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(RSA_AUTH_KEY.getKeyID()).build(),
                new JWTClaimsSet.Builder()
                        .issuer(LendMcpJwtAndDpopVerifier.DEFAULT_EXPECTED_ISSUER)
                        .audience(LendMcpJwtAndDpopVerifier.DEFAULT_EXPECTED_AUDIENCE)
                        .subject("a1")
                        .expirationTime(Date.from(FIXED_NOW.plusSeconds(60)))
                        .build());
        noRolesJwt.sign(new RSASSASigner(RSA_AUTH_KEY));
        assertThatThrownBy(() -> v.verify(
                getReq, "DPoP " + noRolesJwt.serialize(),
                mintEcDpop(EC_DPOP_KEY, "GET", BASE_URL + "/api/v1/lend/mcp/tools", noRolesJwt.serialize())))
                .hasMessageContaining("roles");

        SignedJWT wrongTypDpop = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.ES256).type(JOSEObjectType.JWT).jwk(EC_DPOP_KEY.toPublicJWK()).build(),
                new JWTClaimsSet.Builder().jwtID("j2").issueTime(Date.from(FIXED_NOW)).build());
        wrongTypDpop.sign(new ECDSASigner(EC_DPOP_KEY));
        assertThatThrownBy(() -> v.verify(getReq, "DPoP " + validTok, wrongTypDpop.serialize()))
                .hasMessageContaining("dpop+jwt");

        SignedJWT oldIatDpop = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.ES256).type(new JOSEObjectType("dpop+jwt"))
                        .jwk(EC_DPOP_KEY.toPublicJWK()).build(),
                new JWTClaimsSet.Builder()
                        .jwtID("j3")
                        .issueTime(Date.from(FIXED_NOW.minusSeconds(600)))
                        .claim("htm", "GET")
                        .claim("htu", BASE_URL + "/api/v1/lend/mcp/tools")
                        .build());
        oldIatDpop.sign(new ECDSASigner(EC_DPOP_KEY));
        assertThatThrownBy(() -> v.verify(getReq, "DPoP " + validTok, oldIatDpop.serialize()))
                .hasMessageContaining("iat");

        InMemoryLendMcpIdempotencyStore idemStore = new InMemoryLendMcpIdempotencyStore();
        idemStore.saveSuccess("K:1", "hash-1", "ok", FIXED_NOW);
        assertThat(idemStore.findActive("K:1", "hash-1", FIXED_NOW.plusSeconds(90000))).isEmpty();

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    @SuppressWarnings("unchecked")
    void kafkaOutboxFailsClosedOnBrokerAckFailureAndContractsAreIsolated() throws IOException {
        KafkaTemplate<String, String> failingKafka = mock(KafkaTemplate.class);
        when(failingKafka.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker down")));
        KafkaLendMcpOutboxAdapter adapter = new KafkaLendMcpOutboxAdapter(
                failingKafka, Clock.fixed(FIXED_NOW, ZoneOffset.UTC));
        LendMcpOutboxMessage msg = LendMcpOutboxMessage.pending(
                "evt.lend.mandate.created.v1",
                TRACEPARENT,
                "m-ack-1",
                "m-ack-1",
                FIXED_NOW,
                "{\"mandateId\":\"m-ack-1\"}");
        assertThatThrownBy(() -> adapter.enqueueAndPublish(msg))
                .isInstanceOf(IllegalStateException.class);
        assertThat(adapter.snapshot()).hasSize(1);
        assertThat(adapter.snapshot().getFirst().published()).isFalse();

        // Zero Map<String, Object> in LendMcpController
        boolean usesMap = Arrays.stream(LendMcpController.class.getDeclaredMethods())
                .anyMatch(m -> m.getGenericReturnType().getTypeName().contains("java.util.Map")
                        || Arrays.stream(m.getGenericParameterTypes())
                                .anyMatch(p -> p.getTypeName().contains("java.util.Map")));
        assertThat(usesMap).isFalse();

        Path root = locateRepoRoot();
        String openApi = Files.readString(root.resolve("api/openapi/lend-mandate-mcp-v1.yaml"));
        assertThat(openApi)
                .startsWith("openapi: 3.1.0")
                .contains("jsonSchemaDialect: https://json-schema.org/draft/2020-12/schema")
                .doesNotContain("nullable: true");

        String readme = Files.readString(root.resolve("README.md"));
        assertThat(readme).contains("ELMS-37").contains("lend-mandate-mcp");

        // Zero cross-family leakage across mcp & mandate Java sources
        List<Path> dirs = List.of(
                root.resolve("loan-domain/src/main/java/com/bank/loan/domain/mandate"),
                root.resolve("loan-application/src/main/java/com/bank/loan/application/mcp"),
                root.resolve("loan-infrastructure/src/main/java/com/bank/loan/infrastructure/mcp"));
        for (Path dir : dirs) {
            try (Stream<Path> walk = Files.walk(dir)) {
                for (Path file : walk.filter(p -> p.toString().endsWith(".java")).toList()) {
                    String content = Files.readString(file);
                    assertThat(content)
                            .doesNotContain("openfinance")
                            .doesNotContain("opf.")
                            .doesNotContain("cbdc")
                            .doesNotContain("evpnc");
                }
            }
        }
    }

    private static String mintRsaToken(String subject, List<String> roles, ECKey dpopKey) throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(LendMcpJwtAndDpopVerifier.DEFAULT_EXPECTED_ISSUER)
                .audience(LendMcpJwtAndDpopVerifier.DEFAULT_EXPECTED_AUDIENCE)
                .subject(subject)
                .issueTime(Date.from(FIXED_NOW))
                .expirationTime(Date.from(FIXED_NOW.plusSeconds(600)))
                .claim("roles", roles)
                .claim("cnf", Map.of("jkt", dpopKey.computeThumbprint().toString()))
                .build();
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(RSA_AUTH_KEY.getKeyID()).build(),
                claims);
        jwt.sign(new RSASSASigner(RSA_AUTH_KEY));
        return jwt.serialize();
    }

    private static String mintEcDpop(ECKey dpopKey, String htm, String htu, String accessToken) throws Exception {
        byte[] athBytes = MessageDigest.getInstance("SHA-256")
                .digest(accessToken.getBytes(StandardCharsets.US_ASCII));
        String ath = Base64.getUrlEncoder().withoutPadding().encodeToString(athBytes);
        SignedJWT proof = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.ES256)
                        .type(new JOSEObjectType("dpop+jwt"))
                        .jwk(dpopKey.toPublicJWK())
                        .build(),
                new JWTClaimsSet.Builder()
                        .jwtID(UUID.randomUUID().toString())
                        .issueTime(Date.from(FIXED_NOW))
                        .claim("htm", htm)
                        .claim("htu", htu)
                        .claim("ath", ath)
                        .build());
        proof.sign(new ECDSASigner(dpopKey));
        return proof.serialize();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, Object>> loadAsyncApiPayloadSchemas() throws IOException {
        String yamlText = Files.readString(locateRepoRoot().resolve("api/asyncapi/lend-mandate-mcp-v1.yaml"));
        Map<String, Object> doc = new Yaml().load(yamlText);
        Map<String, Object> channels = (Map<String, Object>) doc.get("channels");
        Map<String, Object> components = (Map<String, Object>) doc.get("components");
        Map<String, Object> messages = (Map<String, Object>) components.get("messages");
        Map<String, Object> schemas = (Map<String, Object>) components.get("schemas");
        Map<String, Map<String, Object>> result = new LinkedHashMap<>();
        for (Object channelObj : channels.values()) {
            Map<String, Object> ch = (Map<String, Object>) channelObj;
            String address = (String) ch.get("address");
            Map<String, Object> msgs = (Map<String, Object>) ch.get("messages");
            Map<String, Object> msgRef = (Map<String, Object>) msgs.values().iterator().next();
            String msgName = ((String) msgRef.get("$ref")).substring("#/components/messages/".length());
            Map<String, Object> msgDef = (Map<String, Object>) messages.get(msgName);
            Map<String, Object> payloadRef = (Map<String, Object>) msgDef.get("payload");
            String schemaName = ((String) payloadRef.get("$ref")).substring("#/components/schemas/".length());
            result.put(address, (Map<String, Object>) schemas.get(schemaName));
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private static void assertPayloadMatchesSchema(
            String topic,
            Map<String, Object> payload,
            Map<String, Object> schema) {
        assertThat(schema).as("AsyncAPI schema for %s", topic).isNotNull();
        assertThat(schema.get("additionalProperties")).isEqualTo(false);
        List<String> required = (List<String>) schema.get("required");
        Map<String, Map<String, Object>> props = (Map<String, Map<String, Object>>) schema.get("properties");
        assertThat(payload.keySet()).containsAll(required);
        assertThat(payload.keySet()).isSubsetOf(props.keySet());
    }

    private static Path locateRepoRoot() throws IOException {
        for (Path p : List.of(Path.of("."), Path.of(".."), Path.of("../.."))) {
            if (Files.exists(p.resolve("settings.gradle"))) {
                return p.toAbsolutePath().normalize();
            }
        }
        throw new IOException("Unable to locate repo root");
    }

    private static RSAKey generateRsaKey() {
        try {
            return new RSAKeyGenerator(2048).keyID("auth-rsa-1").generate();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static ECKey generateEcKey() {
        try {
            return new ECKeyGenerator(Curve.P_256).keyID("dpop-ec-1").generate();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    @Configuration
    @EnableWebMvc
    @EnableTransactionManagement
    @Import({
            LendMcpSecurityConfig.class,
            LendMcpController.class,
            LendMcpProblemAdvice.class,
            LendMandateAndMcpService.class,
            InMemoryLendMandateRepository.class,
            InMemoryHitlApprovalRepository.class,
            InMemoryLendMcpIdempotencyStore.class,
            KafkaLendMcpOutboxAdapter.class,
            InFamilyWalletLoanActionAdapter.class,
            LendMcpAuthJwkRegistry.class,
            LendMcpJwtAndDpopVerifier.class
    })
    static class TestConfig {

        @Bean
        Clock clock() {
            return Clock.fixed(FIXED_NOW, ZoneOffset.UTC);
        }

        @Bean
        RSAPublicKey authRsaPublicKey() {
            try {
                return RSA_AUTH_KEY.toRSAPublicKey();
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        }

        @Bean
        JWK authRsaPublicJwk() {
            return RSA_AUTH_KEY.toPublicJWK();
        }

        @Bean
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, String> kafkaTemplate() {
            return mock(KafkaTemplate.class);
        }

        @Bean
        WalletRepository walletRepository() {
            return new InMemoryWalletLedgerRepository();
        }

        @Bean
        WalletLedgerService walletLedgerService(
                WalletRepository walletRepository,
                KafkaTemplate<String, String> kafkaTemplate,
                Clock clock) {
            return new WalletLedgerService(
                    walletRepository,
                    new KafkaWalletOutboxAdapter(kafkaTemplate),
                    new InMemoryWalletIdempotencyStore(),
                    new InMemoryWalletMandatePolicy(),
                    clock);
        }

        @Bean
        LoanManagementService loanManagementService() {
            Map<LoanId, Loan> loans = new ConcurrentHashMap<>();
            LoanRepository loanRepo = new LoanRepository() {
                @Override
                public Loan save(Loan loan) {
                    loans.put(loan.getId(), loan);
                    return loan;
                }

                @Override
                public Optional<Loan> findById(LoanId loanId) {
                    return Optional.ofNullable(loans.get(loanId));
                }

                @Override
                public List<Loan> findByCustomerId(CustomerId customerId) {
                    return loans.values().stream()
                            .filter(l -> l.getCustomerId().equals(customerId)).toList();
                }

                @Override
                public List<Loan> findByStatus(LoanStatus status) {
                    return loans.values().stream()
                            .filter(l -> l.getStatus() == status).toList();
                }

                @Override
                public boolean existsById(LoanId loanId) {
                    return loans.containsKey(loanId);
                }

                @Override
                public void delete(Loan loan) {
                    loans.remove(loan.getId());
                }

                @Override
                public List<Loan> findOverdueLoans() {
                    return List.of();
                }
            };
            CustomerCreditService creditService = new CustomerCreditService() {
                @Override
                public boolean hasAvailableCredit(CustomerId customerId, Money amount) {
                    return !"cust-low-credit".equals(customerId.getValue());
                }

                @Override
                public boolean reserveCredit(CustomerId customerId, Money amount) {
                    return hasAvailableCredit(customerId, amount);
                }

                @Override
                public boolean releaseCredit(CustomerId customerId, Money amount) {
                    return true;
                }

                @Override
                public Money getAvailableCredit(CustomerId customerId) {
                    return Money.of(new java.math.BigDecimal("100.00"), amountOrDefault());
                }

                private Currency amountOrDefault() {
                    return Currency.getInstance("TRY");
                }
            };
            return new LoanManagementService(loanRepo, creditService);
        }
    }
}
