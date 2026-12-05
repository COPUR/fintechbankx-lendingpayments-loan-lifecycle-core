package com.bank.loan.application.compliance;

import com.bank.loan.application.wallet.MandateViolationException;
import com.bank.loan.domain.Loan;
import com.bank.loan.domain.LoanRepository;
import com.bank.loan.domain.underwriting.CashFlowUnderwritingAssessment;
import com.bank.loan.domain.underwriting.CashFlowUnderwritingEngine;
import com.bank.loan.domain.underwriting.ScoreBand;
import com.bank.loan.domain.underwriting.UnderwritingConsentDeniedException;
import com.bank.loan.domain.underwriting.UnderwritingDecision;
import com.bank.loan.domain.wallet.WalletAccount;
import com.bank.loan.domain.wallet.WalletRepository;
import com.bank.shared.kernel.domain.CustomerId;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Service
@Transactional(noRollbackFor = {MandateViolationException.class, UnderwritingConsentDeniedException.class})
public class CashFlowUnderwritingService {

    static final String CHANNEL_UNDERWRITING = "evt.rsk.risk.v1";
    static final String CHANNEL_DENIED = "evt.rsk.underwriting-denied.v1";

    private final WalletRepository walletRepository;
    private final LoanRepository loanRepository;
    private final CashFlowAssessmentRepository assessmentRepository;
    private final ComplianceIdempotencyPort idempotencyPort;
    private final ComplianceMandatePort mandatePort;
    private final ComplianceOutboxPort outboxPort;
    private final Clock clock;
    private final ObjectMapper objectMapper;

    @Autowired
    public CashFlowUnderwritingService(
            WalletRepository walletRepository,
            LoanRepository loanRepository,
            CashFlowAssessmentRepository assessmentRepository,
            ComplianceIdempotencyPort idempotencyPort,
            ComplianceMandatePort mandatePort,
            ComplianceOutboxPort outboxPort,
            ObjectMapper objectMapper
    ) {
        this(
                walletRepository,
                loanRepository,
                assessmentRepository,
                idempotencyPort,
                mandatePort,
                outboxPort,
                Clock.systemUTC(),
                objectMapper);
    }

    public CashFlowUnderwritingService(
            WalletRepository walletRepository,
            LoanRepository loanRepository,
            CashFlowAssessmentRepository assessmentRepository,
            ComplianceIdempotencyPort idempotencyPort,
            ComplianceMandatePort mandatePort,
            ComplianceOutboxPort outboxPort,
            Clock clock,
            ObjectMapper objectMapper
    ) {
        this.walletRepository = Objects.requireNonNull(walletRepository, "walletRepository must not be null");
        this.loanRepository = Objects.requireNonNull(loanRepository, "loanRepository must not be null");
        this.assessmentRepository = Objects.requireNonNull(
                assessmentRepository, "assessmentRepository must not be null");
        this.idempotencyPort = Objects.requireNonNull(idempotencyPort, "idempotencyPort must not be null");
        this.mandatePort = Objects.requireNonNull(mandatePort, "mandatePort must not be null");
        this.outboxPort = Objects.requireNonNull(outboxPort, "outboxPort must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
    }

    public ComplianceCommandOutcome<CashFlowAssessmentResponse> evaluateCashFlow(
            EvaluateCashFlowUnderwritingCommand cmd,
            String idempotencyKey,
            String traceparent,
            String mandateId
    ) {
        Objects.requireNonNull(cmd, "EvaluateCashFlowUnderwritingCommand must not be null");
        TurkishCreditComplianceService.requireValidIdempotencyKey(idempotencyKey);
        String validTraceparent = TurkishCreditComplianceService.requireValidTraceparent(traceparent);
        String canonical = String.join("|",
                "UNDERWRITE",
                cmd.customerRef(),
                String.valueOf(cmd.requestedPrincipalMinor()),
                String.valueOf(cmd.termMonths()),
                String.valueOf(cmd.nominalMonthlyRateBps()),
                cmd.currency(),
                String.valueOf(cmd.lookbackDays()),
                String.valueOf(cmd.walletHistoryConsentGranted()),
                String.valueOf(cmd.consentId()));
        String requestHash = idempotencyPort.hashPayload(canonical);

        Optional<CashFlowAssessmentResponse> replay = idempotencyPort.findReplay(
                idempotencyKey, requestHash, CashFlowAssessmentResponse.class);
        if (replay.isPresent()) {
            return new ComplianceCommandOutcome<>(replay.get(), true);
        }

        Instant now = Instant.now(clock);
        String assessmentId = "ASM-" + UUID.randomUUID().toString().substring(0, 12);
        CustomerId customerId = CustomerId.of(cmd.customerRef().trim());
        Currency currency = Currency.getInstance(cmd.currency().trim().toUpperCase());
        String normalizedMandate = TurkishCreditComplianceService.normalizeOptional(mandateId);

        try {
            mandatePort.verifyAllowed(normalizedMandate, "CASH_FLOW_UNDERWRITING", cmd.requestedPrincipalMinor());

            List<WalletAccount> inFamilyWallets = walletRepository.findByCustomerId(customerId);
            List<Loan> inFamilyLoans = loanRepository.findByCustomerId(customerId);

            CashFlowUnderwritingAssessment assessment = CashFlowUnderwritingEngine.evaluate(
                    assessmentId,
                    customerId,
                    currency,
                    cmd.requestedPrincipalMinor(),
                    cmd.termMonths(),
                    cmd.nominalMonthlyRateBps(),
                    cmd.lookbackDays(),
                    cmd.walletHistoryConsentGranted(),
                    cmd.consentId(),
                    normalizedMandate,
                    inFamilyWallets,
                    inFamilyLoans,
                    now);
            assessmentRepository.save(assessment);

            String payloadJson = serializePayload(new CashFlowUnderwritingPayload(
                    assessment.assessmentId(),
                    assessment.customerId().getValue(),
                    assessment.currency().getCurrencyCode(),
                    assessment.requestedPrincipalMinor(),
                    assessment.cashFlowScore(),
                    assessment.scoreBand().name(),
                    assessment.decision().name(),
                    assessment.maxEligibleMonthlyInstallmentMinor(),
                    assessment.recommendedMaxPrincipalMinor(),
                    assessment.netMonthlyCashFlowMinor(),
                    assessment.overdueInstallmentCount(),
                    assessment.reasonCodes()));

            outboxPort.enqueue(new ComplianceOutboxMessage(
                    UUID.randomUUID().toString(),
                    CHANNEL_UNDERWRITING,
                    TurkishCreditComplianceService.CE_SOURCE,
                    now,
                    assessment.assessmentId(),
                    validTraceparent,
                    normalizedMandate,
                    TurkishCreditComplianceService.DATACLASS_PSEUDONYMOUS,
                    TurkishCreditComplianceService.DEFAULT_TENANT,
                    assessment.assessmentId(),
                    payloadJson));

            CashFlowAssessmentResponse response = toResponse(assessment);
            idempotencyPort.save(idempotencyKey, requestHash, response);
            return new ComplianceCommandOutcome<>(response, false);
        } catch (MandateViolationException ex) {
            recordDeniedAudit(
                    assessmentId,
                    customerId,
                    currency,
                    cmd,
                    normalizedMandate,
                    validTraceparent,
                    "MANDATE_VIOLATION",
                    List.of("AGENT_MANDATE_VIOLATION"),
                    now);
            throw ex;
        } catch (UnderwritingConsentDeniedException ex) {
            recordDeniedAudit(
                    assessmentId,
                    customerId,
                    currency,
                    cmd,
                    normalizedMandate,
                    validTraceparent,
                    "MISSING_WALLET_CONSENT",
                    List.of("MISSING_WALLET_HISTORY_CONSENT"),
                    now);
            throw ex;
        }
    }

    @Transactional(readOnly = true)
    public CashFlowAssessmentResponse getAssessment(String assessmentId) {
        if (assessmentId == null || assessmentId.isBlank()) {
            throw new IllegalArgumentException("assessmentId must not be blank");
        }
        CashFlowUnderwritingAssessment found = assessmentRepository.findById(assessmentId.trim())
                .orElseThrow(() -> new ComplianceResourceNotFoundException(
                        "Cash-flow assessment not found: " + assessmentId));
        return toResponse(found);
    }

    private void recordDeniedAudit(
            String assessmentId,
            CustomerId customerId,
            Currency currency,
            EvaluateCashFlowUnderwritingCommand cmd,
            String mandateId,
            String traceparent,
            String denialCode,
            List<String> reasonCodes,
            Instant now
    ) {
        CashFlowUnderwritingAssessment denied = new CashFlowUnderwritingAssessment(
                assessmentId,
                customerId,
                currency,
                cmd.requestedPrincipalMinor(),
                cmd.termMonths(),
                cmd.lookbackDays(),
                Boolean.TRUE.equals(cmd.walletHistoryConsentGranted()),
                TurkishCreditComplianceService.normalizeOptional(cmd.consentId()),
                mandateId,
                0,
                ScoreBand.INSUFFICIENT_DATA,
                UnderwritingDecision.DECLINED,
                0L,
                0L,
                0L,
                0L,
                0L,
                0L,
                0L,
                0,
                0,
                reasonCodes,
                now);
        assessmentRepository.save(denied);

        String payloadJson = serializePayload(new CashFlowUnderwritingDeniedPayload(
                assessmentId,
                customerId.getValue(),
                currency.getCurrencyCode(),
                cmd.requestedPrincipalMinor(),
                UnderwritingDecision.DECLINED.name(),
                denialCode,
                reasonCodes));

        outboxPort.enqueue(new ComplianceOutboxMessage(
                UUID.randomUUID().toString(),
                CHANNEL_DENIED,
                TurkishCreditComplianceService.CE_SOURCE,
                now,
                assessmentId,
                traceparent,
                mandateId,
                TurkishCreditComplianceService.DATACLASS_PSEUDONYMOUS,
                TurkishCreditComplianceService.DEFAULT_TENANT,
                assessmentId,
                payloadJson));
    }

    private String serializePayload(Object payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize underwriting outbox payload", ex);
        }
    }

    private static CashFlowAssessmentResponse toResponse(CashFlowUnderwritingAssessment a) {
        return new CashFlowAssessmentResponse(
                a.assessmentId(),
                a.customerId().getValue(),
                a.currency().getCurrencyCode(),
                a.requestedPrincipalMinor(),
                a.termMonths(),
                a.lookbackDays(),
                a.walletHistoryConsentGranted(),
                a.consentId(),
                a.mandateId(),
                a.cashFlowScore(),
                a.scoreBand(),
                a.decision(),
                a.maxEligibleMonthlyInstallmentMinor(),
                a.recommendedMaxPrincipalMinor(),
                a.inflowMinor(),
                a.outflowMinor(),
                a.refundMinor(),
                a.netMonthlyCashFlowMinor(),
                a.existingActivePrincipalMinor(),
                a.overdueInstallmentCount(),
                a.onTimeRepaymentRatioBps(),
                a.reasonCodes(),
                a.evaluatedAt());
    }

    private record CashFlowUnderwritingPayload(
            String assessmentId,
            String customerRef,
            String currency,
            long requestedPrincipalMinor,
            int cashFlowScore,
            String scoreBand,
            String decision,
            long maxEligibleMonthlyInstallmentMinor,
            long recommendedMaxPrincipalMinor,
            long netMonthlyCashFlowMinor,
            int overdueInstallmentCount,
            List<String> reasonCodes
    ) {}

    private record CashFlowUnderwritingDeniedPayload(
            String assessmentId,
            String customerRef,
            String currency,
            long requestedPrincipalMinor,
            String decision,
            String denialCode,
            List<String> reasonCodes
    ) {}
}
