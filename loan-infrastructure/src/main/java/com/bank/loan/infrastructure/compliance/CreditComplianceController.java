package com.bank.loan.infrastructure.compliance;

import com.bank.loan.application.compliance.CashFlowAssessmentResponse;
import com.bank.loan.application.compliance.CashFlowUnderwritingService;
import com.bank.loan.application.compliance.ComplianceCommandOutcome;
import com.bank.loan.application.compliance.ComplianceOutboxSnapshotResponse;
import com.bank.loan.application.compliance.CreateDisclosureCommand;
import com.bank.loan.application.compliance.EvaluateCashFlowUnderwritingCommand;
import com.bank.loan.application.compliance.PreContractDisclosureResponse;
import com.bank.loan.application.compliance.TurkishCreditComplianceService;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;
import java.util.regex.Pattern;

@RestController
public class CreditComplianceController {

    private static final Pattern TRACEPARENT_PATTERN =
            Pattern.compile("^00-(?!0{32})([0-9a-f]{32})-(?!0{16})([0-9a-f]{16})-[0-9a-f]{2}$");

    private final TurkishCreditComplianceService complianceService;
    private final CashFlowUnderwritingService underwritingService;
    private final KafkaComplianceOutboxAdapter outboxAdapter;

    public CreditComplianceController(
            TurkishCreditComplianceService complianceService,
            CashFlowUnderwritingService underwritingService,
            KafkaComplianceOutboxAdapter outboxAdapter
    ) {
        this.complianceService = complianceService;
        this.underwritingService = underwritingService;
        this.outboxAdapter = outboxAdapter;
    }

    @PostMapping("/api/v1/credit-compliance/disclosures")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'BANKER', 'LOAN_OFFICER', 'COMPLIANCE_OFFICER', 'ADMIN')")
    public ResponseEntity<PreContractDisclosureResponse> createDisclosure(
            @RequestHeader("Authorization") String authorization,
            @RequestHeader("DPoP") String dpop,
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader("traceparent") String traceparent,
            @RequestHeader(value = "X-Agent-Mandate-ID", required = false) String mandateId,
            @Valid @RequestBody CreateDisclosureCommand command
    ) {
        requireFapiHeaders(authorization, dpop, interactionId, traceparent);
        ComplianceCommandOutcome<PreContractDisclosureResponse> outcome =
                complianceService.createPreContractDisclosure(command, idempotencyKey, traceparent, mandateId);
        HttpStatus status = outcome.replay() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status)
                .headers(tracingHeaders(interactionId, traceparent))
                .body(outcome.body());
    }

    @GetMapping("/api/v1/credit-compliance/disclosures/{disclosureId}")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'BANKER', 'LOAN_OFFICER', 'COMPLIANCE_OFFICER', 'ADMIN')")
    public ResponseEntity<PreContractDisclosureResponse> getDisclosure(
            @PathVariable("disclosureId") String disclosureId,
            @RequestHeader("Authorization") String authorization,
            @RequestHeader("DPoP") String dpop,
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @RequestHeader("traceparent") String traceparent
    ) {
        requireFapiHeaders(authorization, dpop, interactionId, traceparent);
        return ResponseEntity.ok()
                .headers(tracingHeaders(interactionId, traceparent))
                .body(complianceService.getDisclosure(disclosureId));
    }

    @PostMapping("/api/v1/underwriting/cash-flow-assessments")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'BANKER', 'LOAN_OFFICER', 'RISK_ANALYST', 'ADMIN')")
    public ResponseEntity<CashFlowAssessmentResponse> evaluateCashFlowUnderwriting(
            @RequestHeader("Authorization") String authorization,
            @RequestHeader("DPoP") String dpop,
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader("traceparent") String traceparent,
            @RequestHeader(value = "X-Agent-Mandate-ID", required = false) String mandateId,
            @Valid @RequestBody EvaluateCashFlowUnderwritingCommand command
    ) {
        requireFapiHeaders(authorization, dpop, interactionId, traceparent);
        ComplianceCommandOutcome<CashFlowAssessmentResponse> outcome =
                underwritingService.evaluateCashFlow(command, idempotencyKey, traceparent, mandateId);
        HttpStatus status = outcome.replay() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status)
                .headers(tracingHeaders(interactionId, traceparent))
                .body(outcome.body());
    }

    @GetMapping("/api/v1/underwriting/cash-flow-assessments/{assessmentId}")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'BANKER', 'LOAN_OFFICER', 'RISK_ANALYST', 'ADMIN')")
    public ResponseEntity<CashFlowAssessmentResponse> getCashFlowAssessment(
            @PathVariable("assessmentId") String assessmentId,
            @RequestHeader("Authorization") String authorization,
            @RequestHeader("DPoP") String dpop,
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @RequestHeader("traceparent") String traceparent
    ) {
        requireFapiHeaders(authorization, dpop, interactionId, traceparent);
        return ResponseEntity.ok()
                .headers(tracingHeaders(interactionId, traceparent))
                .body(underwritingService.getAssessment(assessmentId));
    }

    @GetMapping("/api/v1/credit-compliance/outbox")
    @PreAuthorize("hasAnyRole('BANKER', 'COMPLIANCE_OFFICER', 'ADMIN')")
    public ResponseEntity<ComplianceOutboxSnapshotResponse> listOutbox(
            @RequestHeader("Authorization") String authorization,
            @RequestHeader("DPoP") String dpop,
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @RequestHeader("traceparent") String traceparent
    ) {
        requireFapiHeaders(authorization, dpop, interactionId, traceparent);
        return ResponseEntity.ok()
                .headers(tracingHeaders(interactionId, traceparent))
                .body(new ComplianceOutboxSnapshotResponse(outboxAdapter.snapshot()));
    }

    private static void requireFapiHeaders(
            String authorization,
            String dpop,
            String interactionId,
            String traceparent
    ) {
        if (authorization == null || authorization.isBlank()) {
            throw new IllegalArgumentException("Authorization header must not be blank");
        }
        if (dpop == null || dpop.isBlank()) {
            throw new IllegalArgumentException("DPoP header must not be blank");
        }
        if (interactionId == null || interactionId.isBlank()) {
            throw new IllegalArgumentException("X-FAPI-Interaction-ID header must not be blank");
        }
        UUID.fromString(interactionId.trim());
        if (traceparent == null || !TRACEPARENT_PATTERN.matcher(traceparent).matches()) {
            throw new IllegalArgumentException(
                    "traceparent must be non-zero matching ^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$");
        }
    }

    private static HttpHeaders tracingHeaders(String interactionId, String traceparent) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-FAPI-Interaction-ID", interactionId.trim());
        headers.set("traceparent", traceparent);
        return headers;
    }
}
