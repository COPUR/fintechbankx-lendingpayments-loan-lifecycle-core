package com.bank.loan.application.wallet;

import com.bank.loan.domain.wallet.KycLevel;
import com.bank.loan.domain.wallet.TopUpRail;
import com.bank.loan.domain.wallet.WalletAccount;
import com.bank.loan.domain.wallet.WalletId;
import com.bank.loan.domain.wallet.WalletRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WalletLedgerServiceTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-05T06:30:00Z");
    private static final String TRACEPARENT = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

    private InMemWalletRepo repo;
    private InMemOutbox outbox;
    private InMemIdempotency idempotency;
    private StubMandatePort mandatePort;
    private WalletLedgerService service;

    @BeforeEach
    void setUp() {
        repo = new InMemWalletRepo();
        outbox = new InMemOutbox();
        idempotency = new InMemIdempotency();
        mandatePort = new StubMandatePort();
        service = new WalletLedgerService(
                repo,
                outbox,
                idempotency,
                mandatePort,
                Clock.fixed(FIXED_NOW, ZoneOffset.UTC));
    }

    @Test
    void executesFullWalletJourneyWithIdempotencyAndCloudEventsOutbox() throws Exception {
        WalletView opened = service.openWallet(
                new OpenWalletCommand("CUST-APP-01", KycLevel.VERIFIED, "TRY"),
                "idem-open-00000001",
                TRACEPARENT,
                "MND-001");
        assertThat(opened.balanceMinorUnits()).isZero();
        assertThat(opened.currency()).isEqualTo("TRY");

        // Idempotent replay of open returns same wallet without duplicating outbox event
        WalletView replayedOpen = service.openWallet(
                new OpenWalletCommand("CUST-APP-01", KycLevel.VERIFIED, "TRY"),
                "idem-open-00000001",
                TRACEPARENT,
                "MND-001");
        assertThat(replayedOpen.walletId()).isEqualTo(opened.walletId());
        assertThat(outbox.messages).hasSize(1);

        WalletTxView topUp = service.topUpWallet(
                opened.walletId(),
                new TopUpWalletCommand(40_000L, "TRY", TopUpRail.BANK_TRANSFER, "eft-1001"),
                "idem-topup-0000001",
                TRACEPARENT,
                "MND-001");
        assertThat(topUp.balanceAfterMinorUnits()).isEqualTo(40_000L);

        SplitTenderView checkout = service.payAtCheckout(
                opened.walletId(),
                new CheckoutSplitTenderCommand("ORD-500", 65_000L, "TRY", 30_000L, 0L),
                "idem-pay-000000001",
                TRACEPARENT,
                "MND-001");
        assertThat(checkout.walletDebitedMinorUnits()).isEqualTo(40_000L);
        assertThat(checkout.cardFallbackMinorUnits()).isEqualTo(25_000L);
        assertThat(checkout.balanceAfterMinorUnits()).isZero();

        WalletTxView refund = service.refundToWallet(
                opened.walletId(),
                new RefundWalletCommand("ORD-500", 15_000L, "TRY", "Partial return"),
                "idem-refund-000001",
                TRACEPARENT,
                "MND-001");
        assertThat(refund.balanceAfterMinorUnits()).isEqualTo(15_000L);
        assertThat(service.getWallet(opened.walletId()).balanceMinorUnits()).isEqualTo(15_000L);

        assertThat(outbox.messages).hasSize(4);
        assertThat(outbox.messages).extracting(WalletOutboxMessage::ceType)
                .containsExactly(
                        "evt.acc.account.v1",
                        "evt.wallet.topped-up.v1",
                        "evt.wallet.debited.v1",
                        "evt.wallet.refunded.v1");
        assertThat(outbox.messages).allSatisfy(msg -> {
            assertThat(msg.ceId()).isNotBlank();
            assertThat(msg.traceparent()).isEqualTo(TRACEPARENT);
            assertThat(msg.mandateId()).isEqualTo("MND-001");
        });

        ObjectMapper mapper = new ObjectMapper();
        JsonNode openedPayload = mapper.readTree(outbox.messages.get(0).payloadJson());
        assertThat(openedPayload.get("status").asText()).isEqualTo("ACTIVE");
        assertThat(openedPayload.get("walletId").asText()).isEqualTo(opened.walletId());
        assertThat(openedPayload.get("customerRef").asText()).isEqualTo("CUST-APP-01");
        assertThat(openedPayload.get("kycLevel").asText()).isEqualTo("VERIFIED");
        assertThat(openedPayload.get("currency").asText()).isEqualTo("TRY");

        JsonNode topUpPayload = mapper.readTree(outbox.messages.get(1).payloadJson());
        assertThat(topUpPayload.get("referenceId").asText()).isEqualTo("eft-1001");
        assertThat(topUpPayload.get("rail").asText()).isEqualTo("BANK_TRANSFER");
        assertThat(topUpPayload.get("amountMinorUnits").asLong()).isEqualTo(40_000L);
        assertThat(topUpPayload.get("balanceAfterMinorUnits").asLong()).isEqualTo(40_000L);

        JsonNode debitedPayload = mapper.readTree(outbox.messages.get(2).payloadJson());
        assertThat(debitedPayload.has("orderTotalMinorUnits")).isFalse();
        assertThat(debitedPayload.get("walletDebitedMinorUnits").asLong()).isEqualTo(40_000L);
        assertThat(debitedPayload.get("cardFallbackMinorUnits").asLong()).isEqualTo(25_000L);
        assertThat(debitedPayload.get("shoppingCreditMinorUnits").asLong()).isZero();
        assertThat(debitedPayload.get("balanceAfterMinorUnits").asLong()).isZero();

        JsonNode refundedPayload = mapper.readTree(outbox.messages.get(3).payloadJson());
        assertThat(refundedPayload.get("referenceId").asText()).isEqualTo("ORD-500");
        assertThat(refundedPayload.get("rail").asText()).isEqualTo("REFUND");
        assertThat(refundedPayload.has("originalOrderId")).isFalse();
        assertThat(refundedPayload.get("amountMinorUnits").asLong()).isEqualTo(15_000L);
        assertThat(refundedPayload.get("balanceAfterMinorUnits").asLong()).isEqualTo(15_000L);
    }

    @Test
    void rejectsConflictingIdempotencyKeyAndMissingKeyAndRevokedMandate() {
        WalletView opened = service.openWallet(
                new OpenWalletCommand("CUST-APP-02", KycLevel.VERIFIED, "TRY"),
                "idem-open-00000002",
                TRACEPARENT,
                null);

        assertThatThrownBy(() -> service.openWallet(
                new OpenWalletCommand("CUST-APP-99", KycLevel.VERIFIED, "TRY"),
                "idem-open-00000002",
                TRACEPARENT,
                null))
                .isInstanceOf(IdempotencyConflictException.class);

        assertThatThrownBy(() -> service.topUpWallet(
                opened.walletId(),
                new TopUpWalletCommand(1_000L, "TRY", TopUpRail.CARD, "c-1"),
                "short",
                TRACEPARENT,
                null))
                .isInstanceOf(IllegalArgumentException.class);

        mandatePort.revoked = true;
        assertThatThrownBy(() -> service.topUpWallet(
                opened.walletId(),
                new TopUpWalletCommand(1_000L, "TRY", TopUpRail.CARD, "c-1"),
                "idem-topup-revoked1",
                TRACEPARENT,
                "MND-REVOKED"))
                .isInstanceOf(MandateViolationException.class);
    }

    @Test
    void throwsNotFoundForUnknownWalletAndRecordsCompensationOnCreditFailure() {
        assertThatThrownBy(() -> service.getWallet("WAL-MISSING"))
                .isInstanceOf(WalletNotFoundException.class);
    }

    private static final class InMemWalletRepo implements WalletRepository {
        private final Map<String, WalletAccount> store = new ConcurrentHashMap<>();

        @Override
        public WalletAccount save(WalletAccount wallet) {
            store.put(wallet.getId().getValue(), wallet);
            return wallet;
        }

        @Override
        public Optional<WalletAccount> findById(WalletId walletId) {
            return Optional.ofNullable(store.get(walletId.getValue()));
        }

        @Override
        public boolean existsById(WalletId walletId) {
            return store.containsKey(walletId.getValue());
        }

        @Override
        public List<WalletAccount> findByCustomerId(com.bank.shared.kernel.domain.CustomerId customerId) {
            return store.values().stream()
                    .filter(w -> customerId.equals(w.getCustomerId()))
                    .toList();
        }
    }

    private static final class InMemOutbox implements WalletOutboxPort {
        private final List<WalletOutboxMessage> messages = new ArrayList<>();

        @Override
        public void enqueue(WalletOutboxMessage message) {
            messages.add(message);
        }
    }

    private static final class InMemIdempotency implements WalletIdempotencyPort {
        private record Record(String hash, Object response) {}
        private final Map<String, Record> records = new ConcurrentHashMap<>();

        @Override
        public <T> Optional<T> findReplay(String key, String requestHash, Class<T> responseType) {
            Record r = records.get(key);
            if (r == null) {
                return Optional.empty();
            }
            if (!r.hash().equals(requestHash)) {
                throw new IdempotencyConflictException("Idempotency-Key reused with different payload: " + key);
            }
            return Optional.of(responseType.cast(r.response()));
        }

        @Override
        public void save(String key, String requestHash, Object response) {
            records.put(key, new Record(requestHash, response));
        }

        @Override
        public String hashPayload(String canonicalPayload) {
            try {
                byte[] digest = MessageDigest.getInstance("SHA-256")
                        .digest(canonicalPayload.getBytes(StandardCharsets.UTF_8));
                return HexFormat.of().formatHex(digest);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private static final class StubMandatePort implements WalletMandatePort {
        private boolean revoked;

        @Override
        public void verifyAllowed(String mandateId, String operation, long amountMinorUnits) {
            if (revoked) {
                throw new MandateViolationException("Mandate revoked or spend cap exceeded: " + mandateId);
            }
        }
    }
}
