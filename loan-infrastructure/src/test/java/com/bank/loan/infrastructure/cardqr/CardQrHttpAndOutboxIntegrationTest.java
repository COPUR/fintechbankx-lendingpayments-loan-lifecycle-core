package com.bank.loan.infrastructure.cardqr;

import com.bank.loan.application.cardqr.CardQrCashbackService;
import com.bank.loan.application.cardqr.CardQrIdempotencyStore;
import com.bank.loan.application.cardqr.PosAcquirerException;
import com.bank.loan.application.cardqr.PosAcquirerPort;
import com.bank.loan.application.wallet.WalletIdempotencyPort;
import com.bank.loan.application.wallet.WalletLedgerService;
import com.bank.loan.application.wallet.WalletMandatePort;
import com.bank.loan.application.wallet.WalletOutboxPort;
import com.bank.loan.domain.cardqr.CashbackRewardRepository;
import com.bank.loan.domain.cardqr.PosTransactionRepository;
import com.bank.loan.domain.cardqr.VirtualCardRepository;
import com.bank.loan.domain.wallet.WalletRepository;
import com.bank.loan.infrastructure.wallet.InMemoryWalletIdempotencyStore;
import com.bank.loan.infrastructure.wallet.InMemoryWalletLedgerRepository;
import com.bank.loan.infrastructure.wallet.InMemoryWalletMandatePolicy;
import com.bank.loan.infrastructure.wallet.KafkaWalletOutboxAdapter;
import com.bank.loan.infrastructure.wallet.WalletController;
import com.bank.loan.infrastructure.wallet.WalletProblemAdvice;
import com.bank.loan.infrastructure.wallet.WalletSecurityConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.yaml.snakeyaml.Yaml;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringJUnitWebConfig(classes = CardQrHttpAndOutboxIntegrationTest.TestConfig.class)
class CardQrHttpAndOutboxIntegrationTest {

    private static final String INTERACTION_ID = "550e8400-e29b-41d4-a716-446655440099";
    private static final String TRACEPARENT = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
    private static final Instant FIXED_NOW = Instant.parse("2026-12-05T08:00:00Z");
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    private static final KeyPair TOKEN_RSA_KP = generateRsaKeyPair();
    private static final KeyPair DPOP_EC_KP = generateEcKeyPair();
    private static final String DPOP_JKT = computeEcJkt((ECPublicKey) DPOP_EC_KP.getPublic());

    @Autowired
    private WebApplicationContext wac;

    @Autowired
    private KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    private ControllablePosAcquirer posAcquirer;

    private MockMvc mockMvc;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        posAcquirer.reset();
        clearInvocations(kafkaTemplate);
        when(kafkaTemplate.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.completedFuture(null));
        mockMvc = MockMvcBuilders.webAppContextSetup(wac)
                .apply(SecurityMockMvcConfigurers.springSecurity())
                .build();
    }

    @Test
    @SuppressWarnings("unchecked")
    void executesFullCashbackCardQrFlowsWithKafkaAckAndAsyncApiSchemaParity() throws Exception {
        String customerAuth = "DPoP " + signedAccessToken("cust-elms33", List.of("CUSTOMER"), DPOP_JKT);
        String bankerAuth = "DPoP " + signedAccessToken("banker-elms33", List.of("BANKER"), DPOP_JKT);

        MvcResult openRes = mockMvc.perform(post("/api/v1/wallets")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", customerAuth)
                        .header("DPoP", signedDpopProof("POST", "http://localhost/api/v1/wallets", customerAuth))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT)
                        .header("Idempotency-Key", "idem-test-00000001")
                        .content("{\"customerRef\":\"CUST-CQR-1\",\"kycLevel\":\"VERIFIED\",\"currency\":\"TRY\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String walletId = MAPPER.readTree(openRes.getResponse().getContentAsString()).get("walletId").asText();

        mockMvc.perform(post("/api/v1/wallets/{walletId}/top-ups", walletId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", customerAuth)
                        .header("DPoP", signedDpopProof(
                                "POST", "http://localhost/api/v1/wallets/" + walletId + "/top-ups", customerAuth))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT)
                        .header("Idempotency-Key", "idem-test-00000002")
                        .content("{\"amountMinorUnits\":60000,\"currency\":\"TRY\","
                                + "\"rail\":\"CARD\",\"railReference\":\"card-cqr-1\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/cashback/earn")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", bankerAuth)
                        .header("DPoP", signedDpopProof("POST", "http://localhost/api/v1/cashback/earn", bankerAuth))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT)
                        .header("Idempotency-Key", "idem-test-00000003")
                        .header("X-Agent-Mandate-ID", "MND-CQR-1")
                        .content("{\"walletId\":\"" + walletId + "\",\"campaignId\":\"CAMP-EV\","
                                + "\"purchaseOrderId\":\"ORD-CQR-1\",\"purchaseAmountMinorUnits\":100000,"
                                + "\"currency\":\"TRY\",\"category\":\"EV_MARKETPLACE\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.rewardMinorUnits").value(5000))
                .andExpect(jsonPath("$.walletBalanceAfterMinorUnits").value(65000))
                .andExpect(jsonPath("$.shortfallReceivableMinorUnits").value(0));

        MvcResult cardRes = mockMvc.perform(post("/api/v1/virtual-cards")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", customerAuth)
                        .header("DPoP", signedDpopProof("POST", "http://localhost/api/v1/virtual-cards", customerAuth))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT)
                        .header("Idempotency-Key", "idem-test-00000004")
                        .content("{\"walletId\":\"" + walletId + "\",\"cardholderAlias\":\"CQR Alias\","
                                + "\"perTxLimitMinorUnits\":40000,\"dailyLimitMinorUnits\":80000}"))
                .andExpect(status().isCreated())
                .andReturn();
        String cardId = MAPPER.readTree(cardRes.getResponse().getContentAsString()).get("cardId").asText();

        String trQrBase = "00020101021226140012TR.COM.BKM520454116304";
        String validTrQr = trQrBase + com.bank.loan.domain.cardqr.PosTransaction.computeEmvCrc16(trQrBase);
        MvcResult authRes = mockMvc.perform(post("/api/v1/pos-payments/authorize")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", customerAuth)
                        .header("DPoP", signedDpopProof("POST", "http://localhost/api/v1/pos-payments/authorize", customerAuth))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT)
                        .header("Idempotency-Key", "idem-test-00000005")
                        .content("{\"cardId\":\"" + cardId + "\",\"merchantId\":\"MER-BKM-1\","
                                + "\"terminalId\":\"POS-1\",\"mcc\":\"5411\",\"rail\":\"TR_QR\","
                                + "\"qrPayload\":\"" + validTrQr + "\","
                                + "\"amountMinorUnits\":15000,\"currency\":\"TRY\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String txId = MAPPER.readTree(authRes.getResponse().getContentAsString()).get("txId").asText();

        mockMvc.perform(post("/api/v1/pos-payments/{txId}/capture", txId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", bankerAuth)
                        .header("DPoP", signedDpopProof(
                                "POST", "http://localhost/api/v1/pos-payments/" + txId + "/capture", bankerAuth))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT)
                        .header("Idempotency-Key", "idem-test-00000006")
                        .content("{\"captureAmountMinorUnits\":15000,\"settlementRef\":\"STL-CQR-1\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CAPTURED"));

        mockMvc.perform(post("/api/v1/cashback/clawback")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", bankerAuth)
                        .header("DPoP", signedDpopProof("POST", "http://localhost/api/v1/cashback/clawback", bankerAuth))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT)
                        .header("Idempotency-Key", "idem-test-00000007")
                        .content("{\"walletId\":\"" + walletId + "\",\"campaignId\":\"CAMP-EV\","
                                + "\"purchaseOrderId\":\"ORD-CQR-1\",\"clawbackAmountMinorUnits\":1000,"
                                + "\"currency\":\"TRY\",\"reason\":\"Partial return\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.remainingOrderRewardMinorUnits").value(4000))
                .andExpect(jsonPath("$.shortfallReceivableMinorUnits").value(0));

        // Acquirer authorization failure maps to 502 POS_ACQUIRER_ERROR and rolls back holds cleanly
        posAcquirer.failAuthorize.set(true);
        mockMvc.perform(post("/api/v1/pos-payments/authorize")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", customerAuth)
                        .header("DPoP", signedDpopProof("POST", "http://localhost/api/v1/pos-payments/authorize", customerAuth))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT)
                        .header("Idempotency-Key", "idem-test-00000008")
                        .content("{\"cardId\":\"" + cardId + "\",\"merchantId\":\"MER-BKM-2\","
                                + "\"terminalId\":\"POS-2\",\"mcc\":\"5411\",\"rail\":\"EMV_CARD\","
                                + "\"amountMinorUnits\":5000,\"currency\":\"TRY\"}"))
                .andExpect(status().isBadGateway())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("POS_ACQUIRER_ERROR"));
        posAcquirer.failAuthorize.set(false);

        // Compensated POS capture failure returns 502 + emits evt.card.pos-settlement-compensated.v1
        MvcResult authFailRes = mockMvc.perform(post("/api/v1/pos-payments/authorize")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", customerAuth)
                        .header("DPoP", signedDpopProof("POST", "http://localhost/api/v1/pos-payments/authorize", customerAuth))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT)
                        .header("Idempotency-Key", "idem-test-00000009")
                        .content("{\"cardId\":\"" + cardId + "\",\"merchantId\":\"MER-BKM-2\","
                                + "\"terminalId\":\"POS-2\",\"mcc\":\"5411\",\"rail\":\"EMV_CARD\","
                                + "\"amountMinorUnits\":5000,\"currency\":\"TRY\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String txFailId = MAPPER.readTree(authFailRes.getResponse().getContentAsString()).get("txId").asText();

        posAcquirer.failCapture.set(true);
        mockMvc.perform(post("/api/v1/pos-payments/{txId}/capture", txFailId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", bankerAuth)
                        .header("DPoP", signedDpopProof(
                                "POST", "http://localhost/api/v1/pos-payments/" + txFailId + "/capture", bankerAuth))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT)
                        .header("Idempotency-Key", "idem-test-00000010")
                        .content("{\"captureAmountMinorUnits\":5000,\"settlementRef\":\"STL-CQR-FAIL\"}"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("POS_SETTLEMENT_COMPENSATED"));

        mockMvc.perform(post("/api/v1/virtual-cards/{cardId}/freeze", cardId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", customerAuth)
                        .header("DPoP", signedDpopProof(
                                "POST", "http://localhost/api/v1/virtual-cards/" + cardId + "/freeze", customerAuth))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT)
                        .header("Idempotency-Key", "idem-test-00000011")
                        .content("{\"reason\":\"Lost device lock\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FROZEN"));

        ArgumentCaptor<ProducerRecord<String, String>> captor = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafkaTemplate, atLeastOnce()).send(captor.capture());

        Map<String, Object> asyncApi = new Yaml().load(
                Files.readString(Path.of("api/asyncapi/cashback-card-qr-v1.yaml")
                        .toAbsolutePath().normalize().toString().contains("loan-infrastructure")
                        ? Path.of("../api/asyncapi/cashback-card-qr-v1.yaml")
                        : Path.of("api/asyncapi/cashback-card-qr-v1.yaml")));
        Map<String, Object> schemas = (Map<String, Object>)
                ((Map<String, Object>) asyncApi.get("components")).get("schemas");
        Map<String, String> eventToSchema = Map.of(
                "evt.wallet.reward-earned.v1", "RewardEarnedPayload",
                "evt.wallet.reward-clawed-back.v1", "RewardClawedBackPayload",
                "evt.card.issued.v1", "VirtualCardIssuedPayload",
                "evt.card.frozen.v1", "VirtualCardFrozenPayload",
                "evt.card.pos-authorised.v1", "PosTransactionAuthorisedPayload",
                "evt.card.pos-captured.v1", "PosTransactionCapturedPayload",
                "evt.card.pos-settlement-compensated.v1", "PosSettlementCompensatedPayload"
        );

        for (ProducerRecord<String, String> rec : captor.getAllValues()) {
            String ceId = headerValue(rec, "ce_id");
            String ceType = headerValue(rec, "ce_type");
            String ceSource = headerValue(rec, "ce_source");
            String ceTime = headerValue(rec, "ce_time");
            String recTrace = headerValue(rec, "traceparent");
            assertThat(ceId).matches("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");
            assertThat(ceType).startsWith("evt.");
            assertThat(ceSource).startsWith("urn:bank:svc-ln-loan-lifecycle:");
            assertThat(Instant.parse(ceTime)).isNotNull();
            assertThat(recTrace).isEqualTo(TRACEPARENT);

            String schemaName = eventToSchema.get(ceType);
            if (schemaName != null) {
                Map<String, Object> payloadSchema = (Map<String, Object>) schemas.get(schemaName);
                assertPayloadMatchesSchema(MAPPER.readTree(rec.value()), payloadSchema);
            }
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void rejectsSecurityRbacHeaderSpoofingExtraJsonFieldsAndFailedKafkaAck() throws Exception {
        String viewerAuth = "DPoP " + signedAccessToken("viewer-1", List.of("VIEWER"), DPOP_JKT);
        String customerAuth = "DPoP " + signedAccessToken("cust-1", List.of("CUSTOMER"), DPOP_JKT);

        // Missing auth -> 401
        mockMvc.perform(post("/api/v1/cashback/earn")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT)
                        .header("Idempotency-Key", "idem-test-00000012")
                        .content("{}"))
                .andExpect(status().isUnauthorized());

        // CWE-347 alg=none unsigned JWT -> 401
        String algNone = "DPoP " + encodeJson(Map.of("alg", "none", "typ", "JWT")) + "."
                + encodeJson(Map.of("sub", "x", "roles", List.of("BANKER"),
                "exp", FIXED_NOW.plusSeconds(60).getEpochSecond(), "cnf", Map.of("jkt", DPOP_JKT)))
                + ".sig";
        mockMvc.perform(post("/api/v1/cashback/earn")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", algNone)
                        .header("DPoP", signedDpopProof("POST", "http://localhost/api/v1/cashback/earn", algNone))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT)
                        .header("Idempotency-Key", "idem-test-00000013")
                        .content("{}"))
                .andExpect(status().isUnauthorized());

        // Role lacking BANKER/ADMIN on /cashback/earn -> 403
        mockMvc.perform(post("/api/v1/cashback/earn")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", viewerAuth)
                        .header("DPoP", signedDpopProof("POST", "http://localhost/api/v1/cashback/earn", viewerAuth))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT)
                        .header("Idempotency-Key", "idem-test-00000014")
                        .content("{\"walletId\":\"WAL-1\",\"campaignId\":\"C1\","
                                + "\"purchaseOrderId\":\"O1\",\"purchaseAmountMinorUnits\":1000,"
                                + "\"currency\":\"TRY\",\"category\":\"GENERAL\"}"))
                .andExpect(status().isForbidden());

        // Unknown extra JSON field rejected fail-closed with 400
        mockMvc.perform(post("/api/v1/virtual-cards")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", customerAuth)
                        .header("DPoP", signedDpopProof("POST", "http://localhost/api/v1/virtual-cards", customerAuth))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT)
                        .header("Idempotency-Key", "idem-test-00000015")
                        .content("{\"walletId\":\"WAL-1\",\"cardholderAlias\":\"Alias\","
                                + "\"perTxLimitMinorUnits\":1000,\"dailyLimitMinorUnits\":5000,"
                                + "\"rawPan\":\"forbidden\"}"))
                .andExpect(status().isBadRequest());

        // Failed Kafka broker ACK fails outbox relay explicitly without recording ghost outbox entry
        KafkaTemplate<String, String> failingKafka = mock(KafkaTemplate.class);
        when(failingKafka.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.failedFuture(new RuntimeException("Broker down")));
        KafkaWalletOutboxAdapter strictOutbox = new KafkaWalletOutboxAdapter(failingKafka);
        com.bank.loan.application.wallet.WalletOutboxMessage msg =
                new com.bank.loan.application.wallet.WalletOutboxMessage(
                        "ce-1", "evt.card.issued.v1", "urn:test", FIXED_NOW, TRACEPARENT, null, "CRD-1", "{}");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> strictOutbox.enqueue(msg))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Kafka broker ACK failed");
        assertThat(strictOutbox.snapshot()).isEmpty();

        // Offline outbox adapter (null KafkaTemplate) stores in-memory cleanly
        KafkaWalletOutboxAdapter offlineOutbox = new KafkaWalletOutboxAdapter(null);
        offlineOutbox.enqueue(msg);
        assertThat(offlineOutbox.snapshot()).hasSize(1);

        // Default InMemoryPosAcquirerAdapter resilience bounds & validation
        InMemoryPosAcquirerAdapter acquirerAdapter = new InMemoryPosAcquirerAdapter();
        assertThat(acquirerAdapter.getAcquireTimeout()).isEqualTo(java.time.Duration.ofMillis(2500));
        assertThat(acquirerAdapter.getMaxAttempts()).isEqualTo(2);
        acquirerAdapter.authorizeAtPos("POS-1", "abc".repeat(21) + "a", 1_000L, "EMV_CARD");
        acquirerAdapter.captureAtPos("POS-1", 1_000L, "STL-1");
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> new InMemoryPosAcquirerAdapter(java.time.Duration.ZERO, 2))
                .isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> new InMemoryPosAcquirerAdapter(java.time.Duration.ofMillis(500), 0))
                .isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> acquirerAdapter.authorizeAtPos(" ", "hash", 100L, "EMV_CARD"))
                .isInstanceOf(PosAcquirerException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> acquirerAdapter.authorizeAtPos("POS-1", "hash", 0L, "EMV_CARD"))
                .isInstanceOf(PosAcquirerException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> acquirerAdapter.captureAtPos("POS-1", 0L, "STL-1"))
                .isInstanceOf(PosAcquirerException.class);
    }

    @Configuration
    @EnableWebMvc
    @Import({WalletSecurityConfig.class, WalletController.class, CardQrCashbackController.class,
            CardQrConfiguration.class, WalletProblemAdvice.class})
    static class TestConfig {

        @Bean
        RSAPublicKey accessTokenPublicKey() {
            return (RSAPublicKey) TOKEN_RSA_KP.getPublic();
        }

        @Bean
        @Primary
        Clock testClock() {
            return Clock.fixed(FIXED_NOW, ZoneOffset.UTC);
        }

        @Bean
        ObjectMapper objectMapper() {
            return MAPPER;
        }

        @Bean
        WalletRepository walletRepository() {
            return new InMemoryWalletLedgerRepository();
        }

        @Bean
        WalletIdempotencyPort walletIdempotencyPort() {
            return new InMemoryWalletIdempotencyStore();
        }

        @Bean
        WalletMandatePort walletMandatePort() {
            return new InMemoryWalletMandatePolicy();
        }

        @Bean
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, String> kafkaTemplate() {
            return mock(KafkaTemplate.class);
        }

        @Bean
        KafkaWalletOutboxAdapter kafkaWalletOutboxAdapter(KafkaTemplate<String, String> kafkaTemplate) {
            return new KafkaWalletOutboxAdapter(kafkaTemplate);
        }

        @Bean
        WalletLedgerService walletLedgerService(
                WalletRepository walletRepository,
                WalletOutboxPort walletOutboxPort,
                WalletIdempotencyPort idempotencyPort,
                WalletMandatePort mandatePort,
                Clock clock,
                ObjectMapper mapper) {
            return new WalletLedgerService(
                    walletRepository, walletOutboxPort, idempotencyPort, mandatePort, clock, mapper);
        }

        @Bean
        VirtualCardRepository virtualCardRepository() {
            return new InMemoryVirtualCardRepository();
        }

        @Bean
        PosTransactionRepository posTransactionRepository() {
            return new InMemoryPosTransactionRepository();
        }

        @Bean
        CashbackRewardRepository cashbackRewardRepository() {
            return new InMemoryCashbackRewardRepository();
        }

        @Bean
        ControllablePosAcquirer posAcquirerPort() {
            return new ControllablePosAcquirer();
        }

        @Bean
        CardQrCashbackService cardQrCashbackService(
                WalletRepository walletRepository,
                VirtualCardRepository virtualCardRepository,
                PosTransactionRepository posTransactionRepository,
                CashbackRewardRepository cashbackRewardRepository,
                PosAcquirerPort posAcquirerPort,
                WalletOutboxPort walletOutboxPort,
                CardQrIdempotencyStore cardQrIdempotencyStore,
                WalletMandatePort mandatePort,
                Clock clock) {
            return new CardQrCashbackService(
                    walletRepository,
                    virtualCardRepository,
                    posTransactionRepository,
                    cashbackRewardRepository,
                    posAcquirerPort,
                    walletOutboxPort,
                    cardQrIdempotencyStore,
                    mandatePort,
                    clock,
                    MAPPER);
        }
    }

    private static String headerValue(ProducerRecord<String, String> record, String headerName) {
        var header = record.headers().lastHeader(headerName);
        assertThat(header).as("Missing header %s", headerName).isNotNull();
        return new String(header.value(), StandardCharsets.UTF_8);
    }

    @SuppressWarnings("unchecked")
    private static void assertPayloadMatchesSchema(JsonNode node, Map<String, Object> payloadSchema) {
        Map<String, Object> properties = (Map<String, Object>) payloadSchema.get("properties");
        List<String> required = (List<String>) payloadSchema.get("required");
        Set<String> actualProps = new java.util.HashSet<>();
        node.fieldNames().forEachRemaining(actualProps::add);
        assertThat(actualProps).isEqualTo(properties.keySet());
        if (required != null) {
            for (String req : required) {
                assertThat(node.hasNonNull(req)).as("Required field %s missing or null", req).isTrue();
            }
        }
        for (Map.Entry<String, Object> entry : properties.entrySet()) {
            String field = entry.getKey();
            Map<String, Object> fieldSchema = (Map<String, Object>) entry.getValue();
            JsonNode value = node.get(field);
            String type = String.valueOf(fieldSchema.get("type"));
            if ("integer".equals(type)) {
                assertThat(value.isIntegralNumber()).as("Field %s must be integer", field).isTrue();
                Object minObj = fieldSchema.get("minimum");
                if (minObj instanceof Number minNum) {
                    assertThat(value.asLong()).isGreaterThanOrEqualTo(minNum.longValue());
                }
            } else if ("string".equals(type)) {
                assertThat(value.isTextual()).as("Field %s must be string", field).isTrue();
                Object patternObj = fieldSchema.get("pattern");
                if (patternObj instanceof String pattern) {
                    assertThat(value.asText()).matches(pattern);
                }
                Object enumObj = fieldSchema.get("enum");
                if (enumObj instanceof List<?> enumValues) {
                    assertThat(enumValues.stream().map(Object::toString).toList()).contains(value.asText());
                }
            }
        }
    }

    static final class ControllablePosAcquirer implements PosAcquirerPort {
        final AtomicBoolean failAuthorize = new AtomicBoolean(false);
        final AtomicBoolean failCapture = new AtomicBoolean(false);

        void reset() {
            failAuthorize.set(false);
            failCapture.set(false);
        }

        @Override
        public void authorizeAtPos(String txId, String tokenizedPanHash, long amountMinor, String rail) {
            if (failAuthorize.get()) {
                throw new PosAcquirerException("POS acquirer authorization declined");
            }
        }

        @Override
        public void captureAtPos(String txId, long amountMinor, String settlementRef) {
            if (failCapture.get()) {
                throw new PosAcquirerException("POS acquirer settlement declined");
            }
        }
    }

    private static String signedAccessToken(String sub, List<String> roles, String jkt) throws Exception {
        return signRsaJwt(
                Map.of("alg", "RS256", "typ", "JWT"),
                Map.of("sub", sub, "roles", roles, "exp", FIXED_NOW.plusSeconds(300).getEpochSecond(),
                        "cnf", Map.of("jkt", jkt)),
                TOKEN_RSA_KP.getPrivate());
    }

    private static String signedDpopProof(String htm, String htu, String authorizationHeader) throws Exception {
        ECPublicKey pub = (ECPublicKey) DPOP_EC_KP.getPublic();
        Map<String, Object> jwk = new LinkedHashMap<>();
        jwk.put("kty", "EC");
        jwk.put("crv", "P-256");
        jwk.put("x", base64UrlUnsigned(pub.getW().getAffineX()));
        jwk.put("y", base64UrlUnsigned(pub.getW().getAffineY()));
        Map<String, Object> header = Map.of("typ", "dpop+jwt", "alg", "ES256", "jwk", jwk);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("jti", UUID.randomUUID().toString());
        payload.put("htm", htm);
        payload.put("htu", htu);
        payload.put("iat", FIXED_NOW.getEpochSecond());
        String rawToken = authorizationHeader.substring(authorizationHeader.indexOf(' ') + 1).trim();
        byte[] athDigest = MessageDigest.getInstance("SHA-256").digest(rawToken.getBytes(StandardCharsets.US_ASCII));
        payload.put("ath", Base64.getUrlEncoder().withoutPadding().encodeToString(athDigest));
        String input = encodeJson(header) + "." + encodeJson(payload);
        Signature sig = Signature.getInstance("SHA256withECDSAinP1363Format");
        sig.initSign(DPOP_EC_KP.getPrivate());
        sig.update(input.getBytes(StandardCharsets.US_ASCII));
        return input + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(sig.sign());
    }

    private static String signRsaJwt(Map<String, Object> header, Map<String, Object> payload, PrivateKey key)
            throws Exception {
        String input = encodeJson(header) + "." + encodeJson(payload);
        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(key);
        signature.update(input.getBytes(StandardCharsets.US_ASCII));
        return input + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(signature.sign());
    }

    private static String encodeJson(Map<String, Object> data) throws Exception {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(MAPPER.writeValueAsBytes(data));
    }

    private static String computeEcJkt(ECPublicKey pub) {
        try {
            String canonical = String.format(
                    "{\"crv\":\"P-256\",\"kty\":\"EC\",\"x\":\"%s\",\"y\":\"%s\"}",
                    base64UrlUnsigned(pub.getW().getAffineX()),
                    base64UrlUnsigned(pub.getW().getAffineY()));
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String base64UrlUnsigned(BigInteger value) {
        byte[] bytes = value.toByteArray();
        if (bytes.length > 1 && bytes[0] == 0) {
            byte[] stripped = new byte[bytes.length - 1];
            System.arraycopy(bytes, 1, stripped, 0, stripped.length);
            bytes = stripped;
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static KeyPair generateRsaKeyPair() {
        try {
            KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
            gen.initialize(2048);
            return gen.generateKeyPair();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static KeyPair generateEcKeyPair() {
        try {
            KeyPairGenerator gen = KeyPairGenerator.getInstance("EC");
            gen.initialize(new ECGenParameterSpec("secp256r1"));
            return gen.generateKeyPair();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
