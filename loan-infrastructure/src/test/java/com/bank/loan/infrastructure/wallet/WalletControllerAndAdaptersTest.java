package com.bank.loan.infrastructure.wallet;

import com.bank.loan.application.wallet.WalletLedgerService;
import com.bank.loan.application.wallet.WalletOutboxMessage;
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
import org.springframework.http.MediaType;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.nio.charset.StandardCharsets;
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
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringJUnitWebConfig(classes = WalletControllerAndAdaptersTest.TestConfig.class)
class WalletControllerAndAdaptersTest {

    private static final String INTERACTION_ID = "550e8400-e29b-41d4-a716-446655440000";
    private static final String TRACEPARENT = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
    private static final Instant FIXED_NOW = Instant.parse("2026-12-05T07:00:00Z");
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    private static final KeyPair TOKEN_RSA_KEY_PAIR = generateRsaKeyPair();
    private static final KeyPair DPOP_EC_KEY_PAIR = generateEcKeyPair();
    private static final String DPOP_JKT = computeEcJkt((ECPublicKey) DPOP_EC_KEY_PAIR.getPublic());

    @Autowired
    private WebApplicationContext webApplicationContext;

    @Autowired
    private InMemoryWalletMandatePolicy mandatePolicy;

    @Autowired
    private KafkaWalletOutboxAdapter outboxAdapter;

    @Autowired
    private KafkaTemplate<String, String> kafkaTemplate;

    private MockMvc mockMvc;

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
    void runsEndToEndWalletHttpFlowsAndPublishesAsyncApiCompliantPayloadsAndHeaders() throws Exception {
        String customerAuth = "DPoP " + signedAccessToken("cust-subject-1", List.of("CUSTOMER"), DPOP_JKT);
        String bankerAuth = "DPoP " + signedAccessToken("banker-subject-1", List.of("BANKER"), DPOP_JKT);

        MvcResult openRes = mockMvc.perform(post("/api/v1/wallets")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", customerAuth)
                        .header("DPoP", signedDpopProof("POST", "http://localhost/api/v1/wallets", customerAuth))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT)
                        .header("Idempotency-Key", "idem-http-open-001")
                        .header("X-Agent-Mandate-ID", "MND-HTTP-1")
                        .content("""
                                {"customerRef":"CUST-HTTP-1","kycLevel":"VERIFIED","currency":"TRY"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(header().string("X-FAPI-Interaction-ID", INTERACTION_ID))
                .andExpect(header().string("traceparent", TRACEPARENT))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andReturn();

        String walletId = MAPPER.readTree(openRes.getResponse().getContentAsString()).get("walletId").asText();

        mockMvc.perform(post("/api/v1/wallets/{walletId}/top-ups", walletId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", customerAuth)
                        .header("DPoP", signedDpopProof("POST", "http://localhost/api/v1/wallets/" + walletId + "/top-ups", customerAuth))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT)
                        .header("Idempotency-Key", "idem-http-topup-01")
                        .header("X-Agent-Mandate-ID", "MND-HTTP-1")
                        .content("""
                                {"amountMinorUnits":50000,"currency":"TRY","rail":"CARD","railReference":"card-tok-99"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balanceAfterMinorUnits").value(50000));

        mockMvc.perform(post("/api/v1/wallets/{walletId}/checkout-payments", walletId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", customerAuth)
                        .header("DPoP", signedDpopProof("POST", "http://localhost/api/v1/wallets/" + walletId + "/checkout-payments", customerAuth))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT)
                        .header("Idempotency-Key", "idem-http-pay-0001")
                        .header("X-Agent-Mandate-ID", "MND-HTTP-1")
                        .content("""
                                {"orderId":"ORD-HTTP-1","orderTotalMinorUnits":70000,"currency":"TRY","maxCardFallbackMinorUnits":20000,"maxShoppingCreditMinorUnits":10000}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.walletDebitedMinorUnits").value(50000))
                .andExpect(jsonPath("$.cardFallbackMinorUnits").value(20000))
                .andExpect(jsonPath("$.balanceAfterMinorUnits").value(0));

        mockMvc.perform(post("/api/v1/wallets/{walletId}/refunds", walletId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", bankerAuth)
                        .header("DPoP", signedDpopProof("POST", "http://localhost/api/v1/wallets/" + walletId + "/refunds", bankerAuth))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT)
                        .header("Idempotency-Key", "idem-http-ref-0001")
                        .header("X-Agent-Mandate-ID", "MND-HTTP-1")
                        .content("""
                                {"originalOrderId":"ORD-HTTP-1","refundAmountMinorUnits":25000,"currency":"TRY","reason":"Damaged item"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balanceAfterMinorUnits").value(25000));

        mockMvc.perform(get("/api/v1/wallets/{walletId}", walletId)
                        .header("Authorization", customerAuth)
                        .header("DPoP", signedDpopProof("GET", "http://localhost/api/v1/wallets/" + walletId, customerAuth))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balanceMinorUnits").value(25000))
                .andExpect(jsonPath("$.entryCount").value(3));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<ProducerRecord<String, String>> captor = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafkaTemplate, times(4)).send(captor.capture());
        List<ProducerRecord<String, String>> sentRecords = captor.getAllValues();

        JsonNode openedPayload = MAPPER.readTree(sentRecords.get(0).value());
        assertThat(sentRecords.get(0).topic()).isEqualTo("evt.acc.account.v1");
        assertThat(openedPayload.get("walletId").asText()).isEqualTo(walletId);
        assertThat(openedPayload.get("customerRef").asText()).isEqualTo("CUST-HTTP-1");
        assertThat(openedPayload.get("kycLevel").asText()).isEqualTo("VERIFIED");
        assertThat(openedPayload.get("currency").asText()).isEqualTo("TRY");
        assertThat(openedPayload.get("status").asText()).isEqualTo("ACTIVE");
        assertThat(openedPayload.size()).isEqualTo(5);

        JsonNode topUpPayload = MAPPER.readTree(sentRecords.get(1).value());
        assertThat(sentRecords.get(1).topic()).isEqualTo("evt.wallet.topped-up.v1");
        assertThat(topUpPayload.get("walletId").asText()).isEqualTo(walletId);
        assertThat(topUpPayload.get("transactionId").asText()).startsWith("TOP-");
        assertThat(topUpPayload.get("amountMinorUnits").asLong()).isEqualTo(50_000L);
        assertThat(topUpPayload.get("balanceAfterMinorUnits").asLong()).isEqualTo(50_000L);
        assertThat(topUpPayload.get("currency").asText()).isEqualTo("TRY");
        assertThat(topUpPayload.get("referenceId").asText()).isEqualTo("card-tok-99");
        assertThat(topUpPayload.get("rail").asText()).isEqualTo("CARD");
        assertThat(topUpPayload.size()).isEqualTo(7);

        JsonNode debitedPayload = MAPPER.readTree(sentRecords.get(2).value());
        assertThat(sentRecords.get(2).topic()).isEqualTo("evt.wallet.debited.v1");
        assertThat(debitedPayload.get("walletId").asText()).isEqualTo(walletId);
        assertThat(debitedPayload.get("orderId").asText()).isEqualTo("ORD-HTTP-1");
        assertThat(debitedPayload.get("walletDebitedMinorUnits").asLong()).isEqualTo(50_000L);
        assertThat(debitedPayload.get("cardFallbackMinorUnits").asLong()).isEqualTo(20_000L);
        assertThat(debitedPayload.get("shoppingCreditMinorUnits").asLong()).isZero();
        assertThat(debitedPayload.get("balanceAfterMinorUnits").asLong()).isZero();
        assertThat(debitedPayload.get("currency").asText()).isEqualTo("TRY");
        assertThat(debitedPayload.size()).isEqualTo(7);

        ProducerRecord<String, String> lastRecord = sentRecords.get(3);
        JsonNode refundedPayload = MAPPER.readTree(lastRecord.value());
        assertThat(lastRecord.topic()).isEqualTo("evt.wallet.refunded.v1");
        assertThat(refundedPayload.get("walletId").asText()).isEqualTo(walletId);
        assertThat(refundedPayload.get("transactionId").asText()).startsWith("REF-");
        assertThat(refundedPayload.get("amountMinorUnits").asLong()).isEqualTo(25_000L);
        assertThat(refundedPayload.get("balanceAfterMinorUnits").asLong()).isEqualTo(25_000L);
        assertThat(refundedPayload.get("currency").asText()).isEqualTo("TRY");
        assertThat(refundedPayload.get("referenceId").asText()).isEqualTo("ORD-HTTP-1");
        assertThat(refundedPayload.get("rail").asText()).isEqualTo("REFUND");
        assertThat(refundedPayload.has("originalOrderId")).isFalse();
        assertThat(refundedPayload.size()).isEqualTo(7);

        assertThat(new String(lastRecord.headers().lastHeader("ce_type").value(), StandardCharsets.UTF_8))
                .isEqualTo("evt.wallet.refunded.v1");
        assertThat(new String(lastRecord.headers().lastHeader("traceparent").value(), StandardCharsets.UTF_8))
                .isEqualTo(TRACEPARENT);
        assertThat(new String(lastRecord.headers().lastHeader("mandateid").value(), StandardCharsets.UTF_8))
                .isEqualTo("MND-HTTP-1");
        assertThat(outboxAdapter.snapshot())
                .allSatisfy(msg -> assertThat(msg).extracting(WalletOutboxMessage::ceId).isNotNull());
    }

    @Test
    void rejectsMissingOrInvalidAuthorizationDpopAndInsufficientRbacRolesWithRfc9457ProblemDetails() throws Exception {
        String customerAuth = "DPoP " + signedAccessToken("cust-rbac-1", List.of("CUSTOMER"), DPOP_JKT);
        String viewerAuth = "Bearer " + signedAccessToken("viewer-1", List.of("VIEWER"), DPOP_JKT);
        String wrongJktAuth = "DPoP " + signedAccessToken("cust-jkt-bad", List.of("CUSTOMER"), "wrong-thumbprint");

        // Missing Authorization -> 401
        mockMvc.perform(get("/api/v1/wallets/{walletId}", "WAL-1")
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        // Missing DPoP proof -> 401
        mockMvc.perform(get("/api/v1/wallets/{walletId}", "WAL-1")
                        .header("Authorization", customerAuth)
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        // DPoP proof bound to wrong HTTP method -> 401
        mockMvc.perform(get("/api/v1/wallets/{walletId}", "WAL-1")
                        .header("Authorization", customerAuth)
                        .header("DPoP", signedDpopProof("POST", "http://localhost/api/v1/wallets/WAL-1", customerAuth))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        // Access token cnf.jkt mismatch with DPoP JWK thumbprint -> 401
        mockMvc.perform(get("/api/v1/wallets/{walletId}", "WAL-1")
                        .header("Authorization", wrongJktAuth)
                        .header("DPoP", signedDpopProof("GET", "http://localhost/api/v1/wallets/WAL-1", wrongJktAuth))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        // Valid auth + DPoP but unauthorized role VIEWER -> 403
        mockMvc.perform(post("/api/v1/wallets")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", viewerAuth)
                        .header("DPoP", signedDpopProof("POST", "http://localhost/api/v1/wallets", viewerAuth))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT)
                        .header("Idempotency-Key", "idem-http-rbac-001")
                        .content("""
                                {"customerRef":"CUST-RBAC","kycLevel":"VERIFIED","currency":"TRY"}
                                """))
                .andExpect(status().isForbidden())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        // CUSTOMER cannot invoke refund endpoint (BANKER/ADMIN/LOAN_OFFICER only) -> 403
        mockMvc.perform(post("/api/v1/wallets/{walletId}/refunds", "WAL-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", customerAuth)
                        .header("DPoP", signedDpopProof("POST", "http://localhost/api/v1/wallets/WAL-1/refunds", customerAuth))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT)
                        .header("Idempotency-Key", "idem-http-rbac-002")
                        .content("""
                                {"originalOrderId":"ORD-1","refundAmountMinorUnits":1000,"currency":"TRY","reason":"Test"}
                                """))
                .andExpect(status().isForbidden())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void rejectsMissingOrMalformedTraceparentWithRfc9457BadRequest() throws Exception {
        String customerAuth = "DPoP " + signedAccessToken("cust-trace-1", List.of("CUSTOMER"), DPOP_JKT);

        mockMvc.perform(get("/api/v1/wallets/{walletId}", "WAL-TRACE-1")
                        .header("Authorization", customerAuth)
                        .header("DPoP", signedDpopProof("GET", "http://localhost/api/v1/wallets/WAL-TRACE-1", customerAuth))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        mockMvc.perform(get("/api/v1/wallets/{walletId}", "WAL-TRACE-1")
                        .header("Authorization", customerAuth)
                        .header("DPoP", signedDpopProof("GET", "http://localhost/api/v1/wallets/WAL-TRACE-1", customerAuth))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", "not-a-valid-traceparent"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void returnsRfc9457ProblemJsonForNotFoundConflictForbiddenAndUnprocessable() throws Exception {
        String customerAuth = "DPoP " + signedAccessToken("cust-err-1", List.of("CUSTOMER"), DPOP_JKT);

        mockMvc.perform(get("/api/v1/wallets/{walletId}", "WAL-UNKNOWN")
                        .header("Authorization", customerAuth)
                        .header("DPoP", signedDpopProof("GET", "http://localhost/api/v1/wallets/WAL-UNKNOWN", customerAuth))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT))
                .andExpect(status().isNotFound())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("WALLET_NOT_FOUND"));

        mockMvc.perform(post("/api/v1/wallets")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", customerAuth)
                        .header("DPoP", signedDpopProof("POST", "http://localhost/api/v1/wallets", customerAuth))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT)
                        .header("Idempotency-Key", "idem-http-badkyc-1")
                        .content("""
                                {"customerRef":"CUST-BAD","kycLevel":"BASIC","currency":"TRY"}
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("DOMAIN_RULE_VIOLATION"));

        mockMvc.perform(post("/api/v1/wallets")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", customerAuth)
                        .header("DPoP", signedDpopProof("POST", "http://localhost/api/v1/wallets", customerAuth))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT)
                        .header("Idempotency-Key", "idem-http-conf-001")
                        .content("""
                                {"customerRef":"CUST-C1","kycLevel":"VERIFIED","currency":"TRY"}
                                """))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/v1/wallets")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", customerAuth)
                        .header("DPoP", signedDpopProof("POST", "http://localhost/api/v1/wallets", customerAuth))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT)
                        .header("Idempotency-Key", "idem-http-conf-001")
                        .content("""
                                {"customerRef":"CUST-C2","kycLevel":"VERIFIED","currency":"TRY"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));

        mandatePolicy.revoke("MND-BLOCKED");
        mockMvc.perform(post("/api/v1/wallets")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", customerAuth)
                        .header("DPoP", signedDpopProof("POST", "http://localhost/api/v1/wallets", customerAuth))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT)
                        .header("Idempotency-Key", "idem-http-mnd-0001")
                        .header("X-Agent-Mandate-ID", "MND-BLOCKED")
                        .content("""
                                {"customerRef":"CUST-M1","kycLevel":"VERIFIED","currency":"TRY"}
                                """))
                .andExpect(status().isForbidden())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("MANDATE_VIOLATION"));
    }

    private static String signedAccessToken(String sub, List<String> roles, String jkt) throws Exception {
        Map<String, Object> header = Map.of("alg", "RS256", "typ", "JWT");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("sub", sub);
        payload.put("roles", roles);
        payload.put("iat", FIXED_NOW.getEpochSecond());
        payload.put("exp", FIXED_NOW.plusSeconds(3600).getEpochSecond());
        if (jkt != null) {
            payload.put("cnf", Map.of("jkt", jkt));
        }
        return signJwt(header, payload, TOKEN_RSA_KEY_PAIR.getPrivate(), "SHA256withRSA");
    }

    private static String signedDpopProof(String htm, String htu, String authorizationHeader) throws Exception {
        ECPublicKey ecPublicKey = (ECPublicKey) DPOP_EC_KEY_PAIR.getPublic();
        Map<String, Object> jwk = new LinkedHashMap<>();
        jwk.put("kty", "EC");
        jwk.put("crv", "P-256");
        jwk.put("x", base64UrlUnsigned(ecPublicKey.getW().getAffineX().toByteArray(), 32));
        jwk.put("y", base64UrlUnsigned(ecPublicKey.getW().getAffineY().toByteArray(), 32));

        Map<String, Object> header = new LinkedHashMap<>();
        header.put("typ", "dpop+jwt");
        header.put("alg", "ES256");
        header.put("jwk", jwk);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("jti", UUID.randomUUID().toString());
        payload.put("htm", htm);
        payload.put("htu", htu);
        payload.put("iat", FIXED_NOW.getEpochSecond());
        String rawToken = authorizationHeader.substring(authorizationHeader.indexOf(' ') + 1).trim();
        byte[] athDigest = MessageDigest.getInstance("SHA-256").digest(rawToken.getBytes(StandardCharsets.US_ASCII));
        payload.put("ath", Base64.getUrlEncoder().withoutPadding().encodeToString(athDigest));

        return signJwt(header, payload, DPOP_EC_KEY_PAIR.getPrivate(), "SHA256withECDSAinP1363Format");
    }

    private static String signJwt(
            Map<String, Object> header,
            Map<String, Object> payload,
            PrivateKey privateKey,
            String algorithm) throws Exception {
        Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
        String headerEncoded = encoder.encodeToString(MAPPER.writeValueAsBytes(header));
        String payloadEncoded = encoder.encodeToString(MAPPER.writeValueAsBytes(payload));
        String signingInput = headerEncoded + "." + payloadEncoded;
        Signature signature = Signature.getInstance(algorithm);
        signature.initSign(privateKey);
        signature.update(signingInput.getBytes(StandardCharsets.US_ASCII));
        return signingInput + "." + encoder.encodeToString(signature.sign());
    }

    private static String computeEcJkt(ECPublicKey publicKey) {
        try {
            String x = base64UrlUnsigned(publicKey.getW().getAffineX().toByteArray(), 32);
            String y = base64UrlUnsigned(publicKey.getW().getAffineY().toByteArray(), 32);
            String canonical = String.format("{\"crv\":\"P-256\",\"kty\":\"EC\",\"x\":\"%s\",\"y\":\"%s\"}", x, y);
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String base64UrlUnsigned(byte[] raw, int expectedBytes) {
        byte[] fixed = new byte[expectedBytes];
        if (raw.length >= expectedBytes) {
            System.arraycopy(raw, raw.length - expectedBytes, fixed, 0, expectedBytes);
        } else {
            System.arraycopy(raw, 0, fixed, expectedBytes - raw.length, raw.length);
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(fixed);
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

    @Configuration
    @EnableWebMvc
    @Import({WalletSecurityConfig.class, WalletController.class, WalletProblemAdvice.class})
    static class TestConfig {

        @Bean
        Clock testClock() {
            return Clock.fixed(FIXED_NOW, ZoneOffset.UTC);
        }

        @Bean
        ObjectMapper testObjectMapper() {
            return MAPPER;
        }

        @Bean
        RSAPublicKey accessTokenVerificationKey() {
            return (RSAPublicKey) TOKEN_RSA_KEY_PAIR.getPublic();
        }

        @Bean
        InMemoryWalletLedgerRepository walletRepository() {
            return new InMemoryWalletLedgerRepository();
        }

        @Bean
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, String> kafkaTemplate() {
            return mock(KafkaTemplate.class);
        }

        @Bean
        KafkaWalletOutboxAdapter outboxAdapter(KafkaTemplate<String, String> kafkaTemplate) {
            return new KafkaWalletOutboxAdapter(kafkaTemplate);
        }

        @Bean
        InMemoryWalletIdempotencyStore idempotencyStore() {
            return new InMemoryWalletIdempotencyStore();
        }

        @Bean
        InMemoryWalletMandatePolicy mandatePolicy() {
            return new InMemoryWalletMandatePolicy(100_000L, 250_000L);
        }

        @Bean
        WalletLedgerService walletLedgerService(
                InMemoryWalletLedgerRepository repository,
                KafkaWalletOutboxAdapter outboxAdapter,
                InMemoryWalletIdempotencyStore idempotencyStore,
                InMemoryWalletMandatePolicy mandatePolicy,
                Clock clock,
                ObjectMapper objectMapper) {
            return new WalletLedgerService(repository, outboxAdapter, idempotencyStore, mandatePolicy, clock, objectMapper);
        }
    }
}
