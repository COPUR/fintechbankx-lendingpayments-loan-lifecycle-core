package com.bank.loan.infrastructure.compliance;

import com.bank.loan.application.compliance.CashFlowUnderwritingService;
import com.bank.loan.application.compliance.TurkishCreditComplianceService;
import com.bank.loan.domain.LoanRepository;
import com.bank.loan.domain.wallet.KycLevel;
import com.bank.loan.domain.wallet.TopUpRail;
import com.bank.loan.domain.wallet.WalletAccount;
import com.bank.loan.domain.wallet.WalletId;
import com.bank.loan.infrastructure.wallet.InMemoryWalletLedgerRepository;
import com.bank.shared.kernel.domain.CustomerId;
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
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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

@SpringJUnitWebConfig(classes = CreditComplianceControllerAndAdaptersTest.TestConfig.class)
class CreditComplianceControllerAndAdaptersTest {

    private static final String INTERACTION_ID = "550e8400-e29b-41d4-a716-446655440010";
    private static final String TRACEPARENT = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
    private static final Instant FIXED_NOW = Instant.parse("2026-12-05T10:00:00Z");
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    private static final KeyPair TOKEN_RSA_KEY_PAIR = generateRsaKeyPair();
    private static final KeyPair DPOP_EC_KEY_PAIR = generateEcKeyPair();
    private static final String DPOP_JKT = computeEcJkt((ECPublicKey) DPOP_EC_KEY_PAIR.getPublic());

    @Autowired
    private WebApplicationContext webApplicationContext;

    @Autowired
    private InMemoryWalletLedgerRepository walletRepository;

    @Autowired
    private LoanRepository loanRepository;

    @Autowired
    private InMemoryComplianceMandatePolicy mandatePolicy;

    @Autowired
    private KafkaComplianceOutboxAdapter outboxAdapter;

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
    @SuppressWarnings("unchecked")
    void runsEndToEndComplianceAndUnderwritingFlowsWithAsyncApiParityAndAuditOnDenial() throws Exception {
        CustomerId customer = CustomerId.of("CUST-TR-E2E-1");
        Currency tryCurrency = Currency.getInstance("TRY");
        WalletAccount wallet = WalletAccount.open(
                WalletId.of("WLT-TR-E2E-1"), customer, KycLevel.VERIFIED, tryCurrency,
                FIXED_NOW.minus(60, ChronoUnit.DAYS));
        wallet.topUp(350_000L, tryCurrency, TopUpRail.BANK_TRANSFER, "EFT-100",
                FIXED_NOW.minus(40, ChronoUnit.DAYS));
        wallet.topUp(400_000L, tryCurrency, TopUpRail.BANK_TRANSFER, "EFT-200",
                FIXED_NOW.minus(20, ChronoUnit.DAYS));
        wallet.topUp(350_000L, tryCurrency, TopUpRail.CARD, "CARD-300",
                FIXED_NOW.minus(5, ChronoUnit.DAYS));
        walletRepository.save(wallet);
        when(loanRepository.findByCustomerId(customer)).thenReturn(List.of());

        String customerAuth = "DPoP " + signedAccessToken("cust-tr-1", List.of("CUSTOMER"), DPOP_JKT);
        String officerAuth = "DPoP " + signedAccessToken("officer-tr-1", List.of("COMPLIANCE_OFFICER"), DPOP_JKT);

        String disclosurePayload = """
                {
                  "customerRef": "CUST-TR-E2E-1",
                  "loanPurpose": "CONSUMER_CASH",
                  "principalMinor": 1000000,
                  "termMonths": 12,
                  "nominalMonthlyRateBps": 350,
                  "originationFeeMinor": 5000,
                  "currency": "TRY"
                }
                """;

        MvcResult disclosureRes = mockMvc.perform(post("/api/v1/credit-compliance/disclosures")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", customerAuth)
                        .header("DPoP", signedDpopProof("POST", "http://localhost/api/v1/credit-compliance/disclosures"))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT)
                        .header("Idempotency-Key", "idem-tr-disc-0001")
                        .header("X-Agent-Mandate-ID", "MND-TR-OK-1")
                        .content(disclosurePayload))
                .andExpect(status().isCreated())
                .andExpect(header().string("X-FAPI-Interaction-ID", INTERACTION_ID))
                .andExpect(header().string("traceparent", TRACEPARENT))
                .andExpect(jsonPath("$.bsmvBps").value(1500))
                .andExpect(jsonPath("$.kkdfBps").value(1500))
                .andExpect(jsonPath("$.withdrawalRightsDays").value(14))
                .andReturn();

        String disclosureId = MAPPER.readTree(disclosureRes.getResponse().getContentAsString())
                .get("disclosureId").asText();

        // Replay returns 200 OK
        mockMvc.perform(post("/api/v1/credit-compliance/disclosures")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", customerAuth)
                        .header("DPoP", signedDpopProof("POST", "http://localhost/api/v1/credit-compliance/disclosures"))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT)
                        .header("Idempotency-Key", "idem-tr-disc-0001")
                        .content(disclosurePayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.disclosureId").value(disclosureId));

        // GET disclosure returns 200 OK
        mockMvc.perform(get("/api/v1/credit-compliance/disclosures/" + disclosureId)
                        .header("Authorization", customerAuth)
                        .header("DPoP", signedDpopProof("GET", "http://localhost/api/v1/credit-compliance/disclosures/" + disclosureId))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.disclosureId").value(disclosureId));

        // Cash-flow underwriting APPROVED from in-family wallet history
        MvcResult underwritingRes = mockMvc.perform(post("/api/v1/underwriting/cash-flow-assessments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", customerAuth)
                        .header("DPoP", signedDpopProof("POST", "http://localhost/api/v1/underwriting/cash-flow-assessments"))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT)
                        .header("Idempotency-Key", "idem-tr-uw-ok-0001")
                        .header("X-Agent-Mandate-ID", "MND-TR-OK-1")
                        .content("""
                                {
                                  "customerRef": "CUST-TR-E2E-1",
                                  "requestedPrincipalMinor": 450000,
                                  "termMonths": 12,
                                  "nominalMonthlyRateBps": 320,
                                  "currency": "TRY",
                                  "lookbackDays": 90,
                                  "walletHistoryConsentGranted": true,
                                  "consentId": "CNS-WALLET-TR-1"
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.decision").value("APPROVED"))
                .andExpect(jsonPath("$.inflowMinor").value(1100000))
                .andReturn();

        String assessmentId = MAPPER.readTree(underwritingRes.getResponse().getContentAsString())
                .get("assessmentId").asText();

        mockMvc.perform(get("/api/v1/underwriting/cash-flow-assessments/" + assessmentId)
                        .header("Authorization", customerAuth)
                        .header("DPoP", signedDpopProof("GET", "http://localhost/api/v1/underwriting/cash-flow-assessments/" + assessmentId))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.assessmentId").value(assessmentId));

        // Fail-closed consent denial -> 403 CONSENT_REQUIRED + persists audit & emits evt.rsk.underwriting-denied.v1
        mockMvc.perform(post("/api/v1/underwriting/cash-flow-assessments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", customerAuth)
                        .header("DPoP", signedDpopProof("POST", "http://localhost/api/v1/underwriting/cash-flow-assessments"))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT)
                        .header("Idempotency-Key", "idem-tr-uw-deny-0001")
                        .content("""
                                {
                                  "customerRef": "CUST-TR-E2E-1",
                                  "requestedPrincipalMinor": 450000,
                                  "termMonths": 12,
                                  "nominalMonthlyRateBps": 320,
                                  "currency": "TRY",
                                  "lookbackDays": 90,
                                  "walletHistoryConsentGranted": false
                                }
                                """))
                .andExpect(status().isForbidden())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("CONSENT_REQUIRED"));

        // Verify outbox endpoint RBAC: CUSTOMER forbidden, COMPLIANCE_OFFICER allowed
        mockMvc.perform(get("/api/v1/credit-compliance/outbox")
                        .header("Authorization", customerAuth)
                        .header("DPoP", signedDpopProof("GET", "http://localhost/api/v1/credit-compliance/outbox"))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        mockMvc.perform(get("/api/v1/credit-compliance/outbox")
                        .header("Authorization", officerAuth)
                        .header("DPoP", signedDpopProof("GET", "http://localhost/api/v1/credit-compliance/outbox"))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.events.length()").value(3));

        // Verify all 3 emitted Kafka ProducerRecords conform strictly to AsyncAPI 3.0 schemas
        ArgumentCaptor<ProducerRecord<String, String>> captor = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafkaTemplate, times(3)).send(captor.capture());
        List<ProducerRecord<String, String>> records = captor.getAllValues();

        assertThat(records.get(0).topic()).isEqualTo("evt.ln.pre-contract-disclosed.v1");
        assertCloudEventsHeaders(records.get(0), "evt.ln.pre-contract-disclosed.v1");
        assertExactKeys(MAPPER.readTree(records.get(0).value()), Set.of(
                "disclosureId", "customerRef", "loanPurpose", "currency", "principalMinor",
                "termMonths", "nominalMonthlyRateBps", "effectiveAnnualPercentageRateBps",
                "bsmvBps", "kkdfBps", "totalInterestMinor", "totalBsmvMinor", "totalKkdfMinor",
                "originationFeeMinor", "originationFeeBsmvMinor", "totalRepaymentMinor", "withdrawalRightsDays"));

        assertThat(records.get(1).topic()).isEqualTo("evt.rsk.risk.v1");
        assertCloudEventsHeaders(records.get(1), "evt.rsk.risk.v1");
        assertExactKeys(MAPPER.readTree(records.get(1).value()), Set.of(
                "assessmentId", "customerRef", "currency", "requestedPrincipalMinor",
                "cashFlowScore", "scoreBand", "decision", "maxEligibleMonthlyInstallmentMinor",
                "recommendedMaxPrincipalMinor", "netMonthlyCashFlowMinor", "overdueInstallmentCount", "reasonCodes"));

        assertThat(records.get(2).topic()).isEqualTo("evt.rsk.underwriting-denied.v1");
        assertCloudEventsHeaders(records.get(2), "evt.rsk.underwriting-denied.v1");
        assertExactKeys(MAPPER.readTree(records.get(2).value()), Set.of(
                "assessmentId", "customerRef", "currency", "requestedPrincipalMinor",
                "decision", "denialCode", "reasonCodes"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void enforcesFailClosedJwtKeyDpopReplayConflictValidation404RevokedMandateAndBrokerAck() throws Exception {
        String customerAuth = "DPoP " + signedAccessToken("cust-sec-1", List.of("CUSTOMER"), DPOP_JKT);

        // Fail closed when RSAPublicKey is null (CWE-347 safe)
        FailClosedRsaJwtVerifier unconfigured = new FailClosedRsaJwtVerifier(null, MAPPER);
        assertThatThrownBy(() -> unconfigured.verify(customerAuth, FIXED_NOW))
                .isInstanceOf(ComplianceAuthenticationException.class)
                .hasMessageContaining("JWT verification key not configured");

        // PEM loader parses valid public key and rejects invalid PEM
        String pem = "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getEncoder().encodeToString(TOKEN_RSA_KEY_PAIR.getPublic().getEncoded())
                + "\n-----END PUBLIC KEY-----";
        assertThat(CreditComplianceSecurityConfig.parseRsaPublicKeyPem(pem))
                .isEqualTo(TOKEN_RSA_KEY_PAIR.getPublic());
        assertThatThrownBy(() -> CreditComplianceSecurityConfig.parseRsaPublicKeyPem("invalid-pem"))
                .isInstanceOf(IllegalStateException.class);

        // Missing Authorization -> 401
        mockMvc.perform(get("/api/v1/credit-compliance/disclosures/DSC-NONE")
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        // DPoP jti replay -> 401
        String replayedDpop = signedDpopProof("GET", "http://localhost/api/v1/credit-compliance/disclosures/DSC-MISSING");
        mockMvc.perform(get("/api/v1/credit-compliance/disclosures/DSC-MISSING")
                        .header("Authorization", customerAuth)
                        .header("DPoP", replayedDpop)
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("COMPLIANCE_RESOURCE_NOT_FOUND"));

        mockMvc.perform(get("/api/v1/credit-compliance/disclosures/DSC-MISSING")
                        .header("Authorization", customerAuth)
                        .header("DPoP", replayedDpop)
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        // Invalid DTO / all-zero traceparent -> 400 INVALID_REQUEST
        mockMvc.perform(post("/api/v1/credit-compliance/disclosures")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", customerAuth)
                        .header("DPoP", signedDpopProof("POST", "http://localhost/api/v1/credit-compliance/disclosures"))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", "00-00000000000000000000000000000000-00f067aa0ba902b7-01")
                        .header("Idempotency-Key", "idem-tr-bad-trace-1")
                        .content("""
                                {
                                  "customerRef": "CUST-BAD",
                                  "loanPurpose": "CONSUMER_CASH",
                                  "principalMinor": 50000,
                                  "termMonths": 6,
                                  "nominalMonthlyRateBps": 200,
                                  "originationFeeMinor": 0,
                                  "currency": "TRY"
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        // Revoked mandate -> 403 MANDATE_VIOLATION
        mandatePolicy.revoke("MND-REVOKED-TR");
        mockMvc.perform(post("/api/v1/credit-compliance/disclosures")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", customerAuth)
                        .header("DPoP", signedDpopProof("POST", "http://localhost/api/v1/credit-compliance/disclosures"))
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT)
                        .header("Idempotency-Key", "idem-tr-revoked-001")
                        .header("X-Agent-Mandate-ID", "MND-REVOKED-TR")
                        .content("""
                                {
                                  "customerRef": "CUST-REV",
                                  "loanPurpose": "CONSUMER_CASH",
                                  "principalMinor": 50000,
                                  "termMonths": 6,
                                  "nominalMonthlyRateBps": 200,
                                  "originationFeeMinor": 0,
                                  "currency": "TRY"
                                }
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MANDATE_VIOLATION"));

        // 24h TTL expiry & conflict in InMemoryComplianceIdempotencyStore
        AtomicReference<Instant> clockNow = new AtomicReference<>(FIXED_NOW);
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
                return clockNow.get();
            }
        };
        InMemoryComplianceIdempotencyStore idemStore = new InMemoryComplianceIdempotencyStore(mutableClock);
        idemStore.save("idem-ttl-check-1", "hash-1", "ok");
        assertThat(idemStore.findReplay("idem-ttl-check-1", "hash-1", String.class)).contains("ok");
        clockNow.set(FIXED_NOW.plus(25, ChronoUnit.HOURS));
        assertThat(idemStore.findReplay("idem-ttl-check-1", "hash-2", String.class)).isEmpty();

        // Kafka broker ACK failure propagates explicitly
        KafkaTemplate<String, String> failingKafka = mock(KafkaTemplate.class);
        when(failingKafka.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.failedFuture(new RuntimeException("broker down")));
        KafkaComplianceOutboxAdapter failingAdapter = new KafkaComplianceOutboxAdapter(failingKafka);
        assertThatThrownBy(() -> failingAdapter.enqueue(outboxAdapter.snapshot().getFirst()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("broker ACK");
    }

    private static void assertCloudEventsHeaders(ProducerRecord<String, String> record, String expectedType) {
        assertThat(recordHeader(record, "ce_id")).isNotBlank();
        assertThat(recordHeader(record, "ce_type")).isEqualTo(expectedType);
        assertThat(recordHeader(record, "ce_source")).isEqualTo(
                "urn:bank:svc-ln-loan-lifecycle:compliance-underwriting");
        assertThat(recordHeader(record, "ce_time")).isNotBlank();
        assertThat(recordHeader(record, "ce_subject")).isNotBlank();
        assertThat(recordHeader(record, "traceparent")).isEqualTo(TRACEPARENT);
        assertThat(recordHeader(record, "dataclass")).isEqualTo("pseudonymous");
        assertThat(recordHeader(record, "tenant_id")).isEqualTo("lend-tr-01");
    }

    private static String recordHeader(ProducerRecord<String, String> record, String name) {
        var h = record.headers().lastHeader(name);
        return h == null ? null : new String(h.value(), StandardCharsets.UTF_8);
    }

    private static void assertExactKeys(JsonNode node, Set<String> expectedKeys) {
        Set<String> actualKeys = new java.util.HashSet<>();
        node.fieldNames().forEachRemaining(actualKeys::add);
        assertThat(actualKeys).isEqualTo(expectedKeys);
    }

    private static String signedAccessToken(String sub, List<String> roles, String jkt) throws Exception {
        Map<String, Object> header = Map.of("alg", "RS256", "typ", "JWT");
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("sub", sub);
        claims.put("roles", roles);
        claims.put("exp", FIXED_NOW.plusSeconds(3600).getEpochSecond());
        if (jkt != null) {
            claims.put("cnf", Map.of("jkt", jkt));
        }
        return signJwt(header, claims, TOKEN_RSA_KEY_PAIR.getPrivate(), "SHA256withRSA");
    }

    private static String signedDpopProof(String htm, String htu) throws Exception {
        ECPublicKey pub = (ECPublicKey) DPOP_EC_KEY_PAIR.getPublic();
        Map<String, Object> jwk = new LinkedHashMap<>();
        jwk.put("kty", "EC");
        jwk.put("crv", "P-256");
        jwk.put("x", base64UrlUnsigned(pub.getW().getAffineX().toByteArray()));
        jwk.put("y", base64UrlUnsigned(pub.getW().getAffineY().toByteArray()));

        Map<String, Object> header = Map.of("alg", "ES256", "typ", "dpop+jwt", "jwk", jwk);
        Map<String, Object> claims = Map.of(
                "jti", UUID.randomUUID().toString(),
                "htm", htm,
                "htu", htu,
                "iat", FIXED_NOW.getEpochSecond());
        return signJwt(header, claims, DPOP_EC_KEY_PAIR.getPrivate(), "SHA256withECDSAinP1363Format");
    }

    private static String signJwt(
            Map<String, Object> header,
            Map<String, Object> claims,
            PrivateKey key,
            String jcaAlg
    ) throws Exception {
        Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
        String encodedHeader = encoder.encodeToString(MAPPER.writeValueAsBytes(header));
        String encodedPayload = encoder.encodeToString(MAPPER.writeValueAsBytes(claims));
        String input = encodedHeader + "." + encodedPayload;
        Signature sig = Signature.getInstance(jcaAlg);
        sig.initSign(key);
        sig.update(input.getBytes(StandardCharsets.US_ASCII));
        return input + "." + encoder.encodeToString(sig.sign());
    }

    private static String computeEcJkt(ECPublicKey pub) {
        try {
            String x = base64UrlUnsigned(pub.getW().getAffineX().toByteArray());
            String y = base64UrlUnsigned(pub.getW().getAffineY().toByteArray());
            String canonical = String.format("{\"crv\":\"P-256\",\"kty\":\"EC\",\"x\":\"%s\",\"y\":\"%s\"}", x, y);
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String base64UrlUnsigned(byte[] bytes) {
        byte[] unsigned = (bytes.length > 1 && bytes[0] == 0)
                ? java.util.Arrays.copyOfRange(bytes, 1, bytes.length)
                : bytes;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(unsigned);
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
    @Import({CreditComplianceSecurityConfig.class, CreditComplianceController.class, CreditComplianceProblemAdvice.class})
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
        LoanRepository loanRepository() {
            return mock(LoanRepository.class);
        }

        @Bean
        InMemoryPreContractDisclosureRepository disclosureRepository() {
            return new InMemoryPreContractDisclosureRepository();
        }

        @Bean
        InMemoryCashFlowAssessmentRepository assessmentRepository() {
            return new InMemoryCashFlowAssessmentRepository();
        }

        @Bean
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, String> kafkaTemplate() {
            return mock(KafkaTemplate.class);
        }

        @Bean
        KafkaComplianceOutboxAdapter outboxAdapter(KafkaTemplate<String, String> kafkaTemplate) {
            return new KafkaComplianceOutboxAdapter(kafkaTemplate);
        }

        @Bean
        InMemoryComplianceIdempotencyStore idempotencyStore(Clock clock) {
            return new InMemoryComplianceIdempotencyStore(clock);
        }

        @Bean
        InMemoryComplianceMandatePolicy mandatePolicy() {
            return new InMemoryComplianceMandatePolicy(10_000_000L, 50_000_000L);
        }

        @Bean
        TurkishCreditComplianceService complianceService(
                InMemoryPreContractDisclosureRepository disclosureRepository,
                InMemoryComplianceIdempotencyStore idempotencyStore,
                InMemoryComplianceMandatePolicy mandatePolicy,
                KafkaComplianceOutboxAdapter outboxAdapter,
                Clock clock,
                ObjectMapper objectMapper
        ) {
            return new TurkishCreditComplianceService(
                    disclosureRepository, idempotencyStore, mandatePolicy, outboxAdapter, clock, objectMapper);
        }

        @Bean
        CashFlowUnderwritingService underwritingService(
                InMemoryWalletLedgerRepository walletRepository,
                LoanRepository loanRepository,
                InMemoryCashFlowAssessmentRepository assessmentRepository,
                InMemoryComplianceIdempotencyStore idempotencyStore,
                InMemoryComplianceMandatePolicy mandatePolicy,
                KafkaComplianceOutboxAdapter outboxAdapter,
                Clock clock,
                ObjectMapper objectMapper
        ) {
            return new CashFlowUnderwritingService(
                    walletRepository,
                    loanRepository,
                    assessmentRepository,
                    idempotencyStore,
                    mandatePolicy,
                    outboxAdapter,
                    clock,
                    objectMapper);
        }
    }
}
