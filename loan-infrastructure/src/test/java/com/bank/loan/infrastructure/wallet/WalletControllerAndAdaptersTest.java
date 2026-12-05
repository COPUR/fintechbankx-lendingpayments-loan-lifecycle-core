package com.bank.loan.infrastructure.wallet;

import com.bank.loan.application.wallet.WalletLedgerService;
import com.bank.loan.application.wallet.WalletOutboxMessage;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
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

class WalletControllerAndAdaptersTest {

    private static final String INTERACTION_ID = "550e8400-e29b-41d4-a716-446655440000";
    private static final String TRACEPARENT = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private InMemoryWalletLedgerRepository repository;
    private KafkaWalletOutboxAdapter outboxAdapter;
    private InMemoryWalletIdempotencyStore idempotencyStore;
    private InMemoryWalletMandatePolicy mandatePolicy;
    private KafkaTemplate<String, String> kafkaTemplate;
    private MockMvc mockMvc;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        repository = new InMemoryWalletLedgerRepository();
        kafkaTemplate = mock(KafkaTemplate.class);
        when(kafkaTemplate.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.completedFuture(null));
        outboxAdapter = new KafkaWalletOutboxAdapter(kafkaTemplate);
        idempotencyStore = new InMemoryWalletIdempotencyStore();
        mandatePolicy = new InMemoryWalletMandatePolicy(100_000L, 250_000L);
        WalletLedgerService service = new WalletLedgerService(
                repository,
                outboxAdapter,
                idempotencyStore,
                mandatePolicy,
                Clock.fixed(Instant.parse("2026-12-05T07:00:00Z"), ZoneOffset.UTC));
        WalletController controller = new WalletController(service);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new WalletProblemAdvice())
                .build();
    }

    @Test
    void runsEndToEndWalletHttpFlowsAndPublishesCloudEventsHeaders() throws Exception {
        MvcResult openRes = mockMvc.perform(post("/api/v1/wallets")
                        .contentType(MediaType.APPLICATION_JSON)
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
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balanceMinorUnits").value(25000))
                .andExpect(jsonPath("$.entryCount").value(3));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<ProducerRecord<String, String>> captor = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafkaTemplate, times(4)).send(captor.capture());
        ProducerRecord<String, String> lastRecord = captor.getAllValues().getLast();
        assertThat(lastRecord.topic()).isEqualTo("evt.wallet.refunded.v1");
        assertThat(new String(lastRecord.headers().lastHeader("ce_type").value(), StandardCharsets.UTF_8))
                .isEqualTo("evt.wallet.refunded.v1");
        assertThat(new String(lastRecord.headers().lastHeader("traceparent").value(), StandardCharsets.UTF_8))
                .isEqualTo(TRACEPARENT);
        assertThat(new String(lastRecord.headers().lastHeader("mandateid").value(), StandardCharsets.UTF_8))
                .isEqualTo("MND-HTTP-1");
        assertThat(outboxAdapter.snapshot()).hasSize(4)
                .allSatisfy(msg -> assertThat(msg).extracting(WalletOutboxMessage::ceId).isNotNull());
    }

    @Test
    void returnsRfc9457ProblemJsonForNotFoundConflictForbiddenAndUnprocessable() throws Exception {
        mockMvc.perform(get("/api/v1/wallets/{walletId}", "WAL-UNKNOWN")
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT))
                .andExpect(status().isNotFound())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("WALLET_NOT_FOUND"));

        mockMvc.perform(post("/api/v1/wallets")
                        .contentType(MediaType.APPLICATION_JSON)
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
                        .header("X-FAPI-Interaction-ID", INTERACTION_ID)
                        .header("traceparent", TRACEPARENT)
                        .header("Idempotency-Key", "idem-http-conf-001")
                        .content("""
                                {"customerRef":"CUST-C1","kycLevel":"VERIFIED","currency":"TRY"}
                                """))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/v1/wallets")
                        .contentType(MediaType.APPLICATION_JSON)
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
}
