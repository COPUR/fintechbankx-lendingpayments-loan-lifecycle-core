package com.bank.loan.infrastructure.cardqr;

import com.bank.loan.application.cardqr.AuthorizePosPaymentCommand;
import com.bank.loan.application.cardqr.CapturePosPaymentCommand;
import com.bank.loan.application.cardqr.CardQrCashbackService;
import com.bank.loan.application.cardqr.CardQrCommandOutcome;
import com.bank.loan.application.cardqr.CashbackRewardView;
import com.bank.loan.application.cardqr.ClawbackCashbackCommand;
import com.bank.loan.application.cardqr.EarnCashbackCommand;
import com.bank.loan.application.cardqr.FreezeVirtualCardCommand;
import com.bank.loan.application.cardqr.IssueVirtualCardCommand;
import com.bank.loan.application.cardqr.PosPaymentView;
import com.bank.loan.application.cardqr.VirtualCardView;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;
import java.util.regex.Pattern;

@RestController
@RequestMapping("/api/v1")
public class CardQrCashbackController {

    private static final Pattern TRACEPARENT_PATTERN =
            Pattern.compile("^00-(?!0{32})[0-9a-f]{32}-(?!0{16})[0-9a-f]{16}-[0-9a-f]{2}$");

    private final CardQrCashbackService service;

    public CardQrCashbackController(CardQrCashbackService service) {
        this.service = service;
    }

    @PostMapping("/cashback/earn")
    @PreAuthorize("hasAnyRole('BANKER', 'ADMIN', 'LOAN_OFFICER')")
    public ResponseEntity<CashbackRewardView> earnCashback(
            @RequestHeader("Authorization") String authorization,
            @RequestHeader("DPoP") String dpop,
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader("traceparent") String traceparent,
            @RequestHeader(value = "X-Agent-Mandate-ID", required = false) String mandateId,
            @Valid @RequestBody EarnCashbackCommand command
    ) {
        requireFapiHeaders(authorization, dpop, interactionId, traceparent);
        CardQrCommandOutcome<CashbackRewardView> outcome =
                service.earnCashback(command, idempotencyKey, traceparent, mandateId);
        HttpStatus status = outcome.replayed() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status)
                .headers(tracingHeaders(interactionId, traceparent))
                .body(outcome.value());
    }

    @PostMapping("/cashback/clawback")
    @PreAuthorize("hasAnyRole('BANKER', 'ADMIN', 'LOAN_OFFICER')")
    public ResponseEntity<CashbackRewardView> clawbackCashback(
            @RequestHeader("Authorization") String authorization,
            @RequestHeader("DPoP") String dpop,
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader("traceparent") String traceparent,
            @RequestHeader(value = "X-Agent-Mandate-ID", required = false) String mandateId,
            @Valid @RequestBody ClawbackCashbackCommand command
    ) {
        requireFapiHeaders(authorization, dpop, interactionId, traceparent);
        CardQrCommandOutcome<CashbackRewardView> outcome =
                service.clawbackCashback(command, idempotencyKey, traceparent, mandateId);
        return ResponseEntity.ok()
                .headers(tracingHeaders(interactionId, traceparent))
                .body(outcome.value());
    }

    @PostMapping("/virtual-cards")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'BANKER', 'ADMIN')")
    public ResponseEntity<VirtualCardView> issueVirtualCard(
            @RequestHeader("Authorization") String authorization,
            @RequestHeader("DPoP") String dpop,
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader("traceparent") String traceparent,
            @RequestHeader(value = "X-Agent-Mandate-ID", required = false) String mandateId,
            @Valid @RequestBody IssueVirtualCardCommand command
    ) {
        requireFapiHeaders(authorization, dpop, interactionId, traceparent);
        CardQrCommandOutcome<VirtualCardView> outcome =
                service.issueVirtualCard(command, idempotencyKey, traceparent, mandateId);
        HttpStatus status = outcome.replayed() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status)
                .headers(tracingHeaders(interactionId, traceparent))
                .body(outcome.value());
    }

    @PostMapping("/virtual-cards/{cardId}/freeze")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'BANKER', 'ADMIN')")
    public ResponseEntity<VirtualCardView> freezeVirtualCard(
            @PathVariable("cardId") String cardId,
            @RequestHeader("Authorization") String authorization,
            @RequestHeader("DPoP") String dpop,
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader("traceparent") String traceparent,
            @RequestHeader(value = "X-Agent-Mandate-ID", required = false) String mandateId,
            @Valid @RequestBody FreezeVirtualCardCommand command
    ) {
        requireFapiHeaders(authorization, dpop, interactionId, traceparent);
        CardQrCommandOutcome<VirtualCardView> outcome =
                service.freezeVirtualCard(cardId, command, idempotencyKey, traceparent, mandateId);
        return ResponseEntity.ok()
                .headers(tracingHeaders(interactionId, traceparent))
                .body(outcome.value());
    }

    @PostMapping("/pos-payments/authorize")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'BANKER', 'ADMIN')")
    public ResponseEntity<PosPaymentView> authorizePosPayment(
            @RequestHeader("Authorization") String authorization,
            @RequestHeader("DPoP") String dpop,
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader("traceparent") String traceparent,
            @RequestHeader(value = "X-Agent-Mandate-ID", required = false) String mandateId,
            @Valid @RequestBody AuthorizePosPaymentCommand command
    ) {
        requireFapiHeaders(authorization, dpop, interactionId, traceparent);
        CardQrCommandOutcome<PosPaymentView> outcome =
                service.authorizePosPayment(command, idempotencyKey, traceparent, mandateId);
        HttpStatus status = outcome.replayed() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status)
                .headers(tracingHeaders(interactionId, traceparent))
                .body(outcome.value());
    }

    @PostMapping("/pos-payments/{txId}/capture")
    @PreAuthorize("hasAnyRole('BANKER', 'ADMIN', 'LOAN_OFFICER')")
    public ResponseEntity<PosPaymentView> capturePosPayment(
            @PathVariable("txId") String txId,
            @RequestHeader("Authorization") String authorization,
            @RequestHeader("DPoP") String dpop,
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader("traceparent") String traceparent,
            @RequestHeader(value = "X-Agent-Mandate-ID", required = false) String mandateId,
            @Valid @RequestBody CapturePosPaymentCommand command
    ) {
        requireFapiHeaders(authorization, dpop, interactionId, traceparent);
        CardQrCommandOutcome<PosPaymentView> outcome =
                service.capturePosPayment(txId, command, idempotencyKey, traceparent, mandateId);
        return ResponseEntity.ok()
                .headers(tracingHeaders(interactionId, traceparent))
                .body(outcome.value());
    }

    private static void requireFapiHeaders(
            String authorization,
            String dpop,
            String interactionId,
            String traceparent
    ) {
        if (authorization == null || authorization.isBlank() || dpop == null || dpop.isBlank()) {
            throw new IllegalArgumentException("Authorization and DPoP headers must not be blank");
        }
        if (interactionId == null || interactionId.isBlank()) {
            throw new IllegalArgumentException("X-FAPI-Interaction-ID header must not be blank");
        }
        UUID.fromString(interactionId.trim());
        if (traceparent == null || !TRACEPARENT_PATTERN.matcher(traceparent.trim()).matches()) {
            throw new IllegalArgumentException(
                    "traceparent must match non-zero W3C pattern");
        }
    }

    private static HttpHeaders tracingHeaders(String interactionId, String traceparent) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-FAPI-Interaction-ID", interactionId.trim());
        headers.set("traceparent", traceparent.trim());
        return headers;
    }
}
