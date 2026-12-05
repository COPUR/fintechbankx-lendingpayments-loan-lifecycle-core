package com.bank.loan.application.compliance;

import com.bank.loan.application.wallet.MandateViolationException;
import com.bank.loan.domain.compliance.PreContractDisclosure;
import com.bank.loan.domain.compliance.TurkishCreditComplianceCalculator;
import com.bank.loan.domain.compliance.TurkishCreditTaxPolicy;
import com.bank.shared.kernel.domain.CustomerId;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Currency;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
@Transactional(noRollbackFor = {MandateViolationException.class})
public class TurkishCreditComplianceService {

    static final String CE_SOURCE = "urn:bank:svc-ln-loan-lifecycle:compliance-underwriting";
    static final String CHANNEL_DISCLOSED = "evt.ln.pre-contract-disclosed.v1";
    static final String DATACLASS_PSEUDONYMOUS = "pseudonymous";
    static final String DEFAULT_TENANT = "lend-tr-01";

    private static final Pattern IDEMPOTENCY_PATTERN = Pattern.compile("^[a-zA-Z0-9_-]{16,64}$");
    private static final Pattern TRACEPARENT_PATTERN =
            Pattern.compile("^00-(?!0{32})([0-9a-f]{32})-(?!0{16})([0-9a-f]{16})-[0-9a-f]{2}$");

    private final PreContractDisclosureRepository disclosureRepository;
    private final ComplianceIdempotencyPort idempotencyPort;
    private final ComplianceMandatePort mandatePort;
    private final ComplianceOutboxPort outboxPort;
    private final Clock clock;
    private final ObjectMapper objectMapper;

    @Autowired
    public TurkishCreditComplianceService(
            PreContractDisclosureRepository disclosureRepository,
            ComplianceIdempotencyPort idempotencyPort,
            ComplianceMandatePort mandatePort,
            ComplianceOutboxPort outboxPort,
            ObjectMapper objectMapper
    ) {
        this(disclosureRepository, idempotencyPort, mandatePort, outboxPort, Clock.systemUTC(), objectMapper);
    }

    public TurkishCreditComplianceService(
            PreContractDisclosureRepository disclosureRepository,
            ComplianceIdempotencyPort idempotencyPort,
            ComplianceMandatePort mandatePort,
            ComplianceOutboxPort outboxPort,
            Clock clock,
            ObjectMapper objectMapper
    ) {
        this.disclosureRepository = Objects.requireNonNull(
                disclosureRepository, "disclosureRepository must not be null");
        this.idempotencyPort = Objects.requireNonNull(idempotencyPort, "idempotencyPort must not be null");
        this.mandatePort = Objects.requireNonNull(mandatePort, "mandatePort must not be null");
        this.outboxPort = Objects.requireNonNull(outboxPort, "outboxPort must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
    }

    public ComplianceCommandOutcome<PreContractDisclosureResponse> createPreContractDisclosure(
            CreateDisclosureCommand cmd,
            String idempotencyKey,
            String traceparent,
            String mandateId
    ) {
        Objects.requireNonNull(cmd, "CreateDisclosureCommand must not be null");
        requireValidIdempotencyKey(idempotencyKey);
        String validTraceparent = requireValidTraceparent(traceparent);
        String canonical = String.join("|",
                "DISCLOSE",
                cmd.customerRef(),
                cmd.loanPurpose().name(),
                String.valueOf(cmd.principalMinor()),
                String.valueOf(cmd.termMonths()),
                String.valueOf(cmd.nominalMonthlyRateBps()),
                String.valueOf(cmd.originationFeeMinor()),
                cmd.currency(),
                String.valueOf(cmd.bsmvBpsOverride()),
                String.valueOf(cmd.kkdfBpsOverride()),
                String.valueOf(cmd.kkdfAppliesToOriginationFee()));
        String requestHash = idempotencyPort.hashPayload(canonical);

        Optional<PreContractDisclosureResponse> replay = idempotencyPort.findReplay(
                idempotencyKey, requestHash, PreContractDisclosureResponse.class);
        if (replay.isPresent()) {
            return new ComplianceCommandOutcome<>(replay.get(), true);
        }

        mandatePort.verifyAllowed(mandateId, "PRE_CONTRACT_DISCLOSURE", cmd.principalMinor());

        Instant now = Instant.now(clock);
        TurkishCreditTaxPolicy basePolicy = TurkishCreditTaxPolicy.forPurpose(cmd.loanPurpose());
        TurkishCreditTaxPolicy effectivePolicy = new TurkishCreditTaxPolicy(
                cmd.bsmvBpsOverride() != null ? cmd.bsmvBpsOverride() : basePolicy.bsmvBps(),
                cmd.kkdfBpsOverride() != null ? cmd.kkdfBpsOverride() : basePolicy.kkdfBps(),
                cmd.kkdfAppliesToOriginationFee() != null
                        ? cmd.kkdfAppliesToOriginationFee()
                        : basePolicy.kkdfAppliesToOriginationFee(),
                basePolicy.statutoryReference(),
                basePolicy.counselVerificationItems());

        String disclosureId = "DSC-" + UUID.randomUUID().toString().substring(0, 12);
        PreContractDisclosure disclosure = TurkishCreditComplianceCalculator.calculateDisclosure(
                disclosureId,
                CustomerId.of(cmd.customerRef().trim()),
                cmd.loanPurpose(),
                Currency.getInstance(cmd.currency().trim().toUpperCase()),
                cmd.principalMinor(),
                cmd.termMonths(),
                cmd.nominalMonthlyRateBps(),
                cmd.originationFeeMinor(),
                effectivePolicy,
                now);
        disclosureRepository.save(disclosure);

        String payloadJson = serializePayload(new PreContractDisclosedPayload(
                disclosure.disclosureId(),
                disclosure.customerId().getValue(),
                disclosure.loanPurpose().name(),
                disclosure.currency().getCurrencyCode(),
                disclosure.principalMinor(),
                disclosure.termMonths(),
                disclosure.nominalMonthlyRateBps(),
                disclosure.effectiveAnnualPercentageRateBps(),
                disclosure.bsmvBps(),
                disclosure.kkdfBps(),
                disclosure.totalInterestMinor(),
                disclosure.totalBsmvMinor(),
                disclosure.totalKkdfMinor(),
                disclosure.originationFeeMinor(),
                disclosure.originationFeeBsmvMinor(),
                disclosure.totalRepaymentMinor(),
                disclosure.withdrawalRightsDays()));

        outboxPort.enqueue(new ComplianceOutboxMessage(
                UUID.randomUUID().toString(),
                CHANNEL_DISCLOSED,
                CE_SOURCE,
                now,
                disclosure.disclosureId(),
                validTraceparent,
                normalizeOptional(mandateId),
                DATACLASS_PSEUDONYMOUS,
                DEFAULT_TENANT,
                disclosure.disclosureId(),
                payloadJson));

        PreContractDisclosureResponse response = toResponse(disclosure);
        idempotencyPort.save(idempotencyKey, requestHash, response);
        return new ComplianceCommandOutcome<>(response, false);
    }

    @Transactional(readOnly = true)
    public PreContractDisclosureResponse getDisclosure(String disclosureId) {
        if (disclosureId == null || disclosureId.isBlank()) {
            throw new IllegalArgumentException("disclosureId must not be blank");
        }
        PreContractDisclosure found = disclosureRepository.findById(disclosureId.trim())
                .orElseThrow(() -> new ComplianceResourceNotFoundException(
                        "Pre-contract disclosure not found: " + disclosureId));
        return toResponse(found);
    }

    static void requireValidIdempotencyKey(String idempotencyKey) {
        if (idempotencyKey == null || !IDEMPOTENCY_PATTERN.matcher(idempotencyKey).matches()) {
            throw new IllegalArgumentException("Idempotency-Key must match ^[a-zA-Z0-9_-]{16,64}$");
        }
    }

    static String requireValidTraceparent(String traceparent) {
        if (traceparent == null || !TRACEPARENT_PATTERN.matcher(traceparent).matches()) {
            throw new IllegalArgumentException(
                    "traceparent must be a non-zero W3C traceparent ^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$");
        }
        return traceparent;
    }

    static String normalizeOptional(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    private String serializePayload(Object payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize compliance outbox payload", ex);
        }
    }

    private static PreContractDisclosureResponse toResponse(PreContractDisclosure d) {
        return new PreContractDisclosureResponse(
                d.disclosureId(),
                d.customerId().getValue(),
                d.loanPurpose(),
                d.currency().getCurrencyCode(),
                d.principalMinor(),
                d.termMonths(),
                d.nominalMonthlyRateBps(),
                d.nominalAnnualRateBps(),
                d.effectiveAnnualPercentageRateBps(),
                d.bsmvBps(),
                d.kkdfBps(),
                d.totalInterestMinor(),
                d.totalBsmvMinor(),
                d.totalKkdfMinor(),
                d.originationFeeMinor(),
                d.originationFeeBsmvMinor(),
                d.totalTaxMinor(),
                d.totalRepaymentMinor(),
                d.firstInstallmentMinor(),
                d.withdrawalRightsDays(),
                d.policy().statutoryReference(),
                d.policy().counselVerificationItems(),
                d.schedule().stream()
                        .map(s -> new InstallmentTaxBreakdownView(
                                s.installmentNumber(),
                                s.principalMinor(),
                                s.interestMinor(),
                                s.bsmvMinor(),
                                s.kkdfMinor(),
                                s.totalInstallmentMinor(),
                                s.remainingPrincipalMinor()))
                        .toList(),
                d.issuedAt(),
                d.validUntil());
    }

    private record PreContractDisclosedPayload(
            String disclosureId,
            String customerRef,
            String loanPurpose,
            String currency,
            long principalMinor,
            int termMonths,
            int nominalMonthlyRateBps,
            int effectiveAnnualPercentageRateBps,
            int bsmvBps,
            int kkdfBps,
            long totalInterestMinor,
            long totalBsmvMinor,
            long totalKkdfMinor,
            long originationFeeMinor,
            long originationFeeBsmvMinor,
            long totalRepaymentMinor,
            int withdrawalRightsDays
    ) {}
}
