package com.bank.loan.application.compliance;

import com.bank.loan.application.wallet.IdempotencyConflictException;
import com.bank.loan.application.wallet.MandateViolationException;
import com.bank.loan.domain.Loan;
import com.bank.loan.domain.LoanRepository;
import com.bank.loan.domain.compliance.LoanPurposeCategory;
import com.bank.loan.domain.compliance.PreContractDisclosure;
import com.bank.loan.domain.underwriting.CashFlowUnderwritingAssessment;
import com.bank.loan.domain.underwriting.UnderwritingConsentDeniedException;
import com.bank.loan.domain.underwriting.UnderwritingDecision;
import com.bank.loan.domain.wallet.KycLevel;
import com.bank.loan.domain.wallet.TopUpRail;
import com.bank.loan.domain.wallet.WalletAccount;
import com.bank.loan.domain.wallet.WalletId;
import com.bank.loan.domain.wallet.WalletRepository;
import com.bank.shared.kernel.domain.CustomerId;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Currency;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TurkishCreditComplianceAndUnderwritingServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-05T10:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String TRACEPARENT = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void createsReplaysAndDetectsConflictForPreContractDisclosureWithAsyncApiOutbox() throws Exception {
        Map<String, PreContractDisclosure> disclosureStore = new HashMap<>();
        PreContractDisclosureRepository repo = new PreContractDisclosureRepository() {
            @Override
            public PreContractDisclosure save(PreContractDisclosure d) {
                disclosureStore.put(d.disclosureId(), d);
                return d;
            }

            @Override
            public Optional<PreContractDisclosure> findById(String id) {
                return Optional.ofNullable(disclosureStore.get(id));
            }
        };
        TestIdempotencyStore idem = new TestIdempotencyStore();
        List<ComplianceOutboxMessage> outbox = new ArrayList<>();
        TurkishCreditComplianceService service = new TurkishCreditComplianceService(
                repo, idem, (m, o, a) -> {}, outbox::add, CLOCK, MAPPER);

        CreateDisclosureCommand cmd = new CreateDisclosureCommand(
                "CUST-APP-1", LoanPurposeCategory.CONSUMER_CASH, 1_000_000L, 12, 320, 4_000L, "TRY",
                null, null, null);

        ComplianceCommandOutcome<PreContractDisclosureResponse> first = service.createPreContractDisclosure(
                cmd, "idem-disclosure-0001", TRACEPARENT, "MND-APP-1");
        assertThat(first.replay()).isFalse();
        assertThat(first.body().effectiveAnnualPercentageRateBps()).isGreaterThan(3840);
        assertThat(service.getDisclosure(first.body().disclosureId())).isEqualTo(first.body());

        ComplianceCommandOutcome<PreContractDisclosureResponse> replay = service.createPreContractDisclosure(
                cmd, "idem-disclosure-0001", TRACEPARENT, "MND-APP-1");
        assertThat(replay.replay()).isTrue();
        assertThat(outbox).hasSize(1);

        JsonNode eventJson = MAPPER.readTree(outbox.getFirst().payloadJson());
        assertThat(eventJson.get("disclosureId").asText()).isEqualTo(first.body().disclosureId());
        assertThat(eventJson.get("bsmvBps").asInt()).isEqualTo(1500);
        assertThat(eventJson.get("kkdfBps").asInt()).isEqualTo(1500);

        CreateDisclosureCommand mismatched = new CreateDisclosureCommand(
                "CUST-APP-1", LoanPurposeCategory.SHOPPING_CREDIT, 2_000_000L, 12, 320, 4_000L, "TRY",
                null, null, null);
        assertThatThrownBy(() -> service.createPreContractDisclosure(
                mismatched, "idem-disclosure-0001", TRACEPARENT, "MND-APP-1"))
                .isInstanceOf(IdempotencyConflictException.class);

        assertThatThrownBy(() -> service.createPreContractDisclosure(
                cmd, "idem-disclosure-0002", "00-00000000000000000000000000000000-00f067aa0ba902b7-01", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("traceparent");

        assertThatThrownBy(() -> service.getDisclosure("DSC-MISSING"))
                .isInstanceOf(ComplianceResourceNotFoundException.class);
    }

    @Test
    void persistsDenialAuditAndOutboxOnConsentOrMandateFailureAndScoresInFamilyHistory() throws Exception {
        CustomerId customer = CustomerId.of("CUST-UW-APP-1");
        WalletAccount wallet = WalletAccount.open(
                WalletId.of("WLT-UW-1"), customer, KycLevel.VERIFIED, Currency.getInstance("TRY"),
                NOW.minus(60, ChronoUnit.DAYS));
        wallet.topUp(400_000L, Currency.getInstance("TRY"), TopUpRail.BANK_TRANSFER, "EFT-1",
                NOW.minus(35, ChronoUnit.DAYS));
        wallet.topUp(450_000L, Currency.getInstance("TRY"), TopUpRail.CARD, "CARD-2",
                NOW.minus(15, ChronoUnit.DAYS));

        WalletRepository walletRepo = mock(WalletRepository.class);
        when(walletRepo.findByCustomerId(customer)).thenReturn(List.of(wallet));
        LoanRepository loanRepo = mock(LoanRepository.class);
        when(loanRepo.findByCustomerId(customer)).thenReturn(List.of());

        Map<String, CashFlowUnderwritingAssessment> assessmentStore = new HashMap<>();
        CashFlowAssessmentRepository assessmentRepo = new CashFlowAssessmentRepository() {
            @Override
            public CashFlowUnderwritingAssessment save(CashFlowUnderwritingAssessment a) {
                assessmentStore.put(a.assessmentId(), a);
                return a;
            }

            @Override
            public Optional<CashFlowUnderwritingAssessment> findById(String id) {
                return Optional.ofNullable(assessmentStore.get(id));
            }
        };
        TestIdempotencyStore idem = new TestIdempotencyStore();
        List<ComplianceOutboxMessage> outbox = new ArrayList<>();
        ComplianceMandatePort mandatePort = (m, o, a) -> {
            if ("MND-REVOKED".equals(m)) {
                throw new MandateViolationException("Mandate revoked");
            }
        };

        CashFlowUnderwritingService service = new CashFlowUnderwritingService(
                walletRepo, loanRepo, assessmentRepo, idem, mandatePort, outbox::add, CLOCK, MAPPER);

        EvaluateCashFlowUnderwritingCommand noConsent = new EvaluateCashFlowUnderwritingCommand(
                customer.getValue(), 300_000L, 12, 300, "TRY", 90, false, null);
        assertThatThrownBy(() -> service.evaluateCashFlow(
                noConsent, "idem-uw-noconsent-1", TRACEPARENT, "MND-OK-1"))
                .isInstanceOf(UnderwritingConsentDeniedException.class);
        assertThat(assessmentStore).hasSize(1);
        assertThat(outbox).hasSize(1);
        assertThat(outbox.getFirst().ceType()).isEqualTo("evt.rsk.underwriting-denied.v1");
        assertThat(MAPPER.readTree(outbox.getFirst().payloadJson()).get("denialCode").asText())
                .isEqualTo("MISSING_WALLET_CONSENT");

        EvaluateCashFlowUnderwritingCommand okCmd = new EvaluateCashFlowUnderwritingCommand(
                customer.getValue(), 300_000L, 12, 300, "TRY", 90, true, "CONSENT-APP-1");
        assertThatThrownBy(() -> service.evaluateCashFlow(
                okCmd, "idem-uw-revoked-1", TRACEPARENT, "MND-REVOKED"))
                .isInstanceOf(MandateViolationException.class);
        assertThat(assessmentStore).hasSize(2);
        assertThat(outbox).hasSize(2);
        assertThat(MAPPER.readTree(outbox.get(1).payloadJson()).get("denialCode").asText())
                .isEqualTo("MANDATE_VIOLATION");

        ComplianceCommandOutcome<CashFlowAssessmentResponse> approved = service.evaluateCashFlow(
                okCmd, "idem-uw-approved-1", TRACEPARENT, "MND-OK-1");
        assertThat(approved.replay()).isFalse();
        assertThat(approved.body().decision()).isEqualTo(UnderwritingDecision.APPROVED);
        assertThat(service.getAssessment(approved.body().assessmentId())).isEqualTo(approved.body());
        assertThat(outbox).hasSize(3);
        assertThat(outbox.get(2).ceType()).isEqualTo("evt.rsk.risk.v1");
    }

    private static final class TestIdempotencyStore implements ComplianceIdempotencyPort {

        private record Entry(String hash, Object body) {}

        private final Map<String, Entry> map = new HashMap<>();

        @Override
        public <T> Optional<T> findReplay(String key, String requestHash, Class<T> responseType) {
            Entry e = map.get(key);
            if (e == null) {
                return Optional.empty();
            }
            if (!e.hash().equals(requestHash)) {
                throw new IdempotencyConflictException("Mismatch for " + key);
            }
            return Optional.of(responseType.cast(e.body()));
        }

        @Override
        public void save(String key, String requestHash, Object response) {
            map.putIfAbsent(key, new Entry(requestHash, response));
        }

        @Override
        public String hashPayload(String canonicalPayload) {
            try {
                return HexFormat.of().formatHex(
                        MessageDigest.getInstance("SHA-256").digest(canonicalPayload.getBytes(StandardCharsets.UTF_8)));
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        }
    }
}
