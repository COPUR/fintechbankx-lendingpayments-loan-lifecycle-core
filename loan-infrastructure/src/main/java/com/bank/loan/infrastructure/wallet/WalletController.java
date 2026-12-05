package com.bank.loan.infrastructure.wallet;

import com.bank.loan.application.wallet.CheckoutSplitTenderCommand;
import com.bank.loan.application.wallet.OpenWalletCommand;
import com.bank.loan.application.wallet.RefundWalletCommand;
import com.bank.loan.application.wallet.SplitTenderView;
import com.bank.loan.application.wallet.TopUpWalletCommand;
import com.bank.loan.application.wallet.WalletLedgerService;
import com.bank.loan.application.wallet.WalletTxView;
import com.bank.loan.application.wallet.WalletView;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;
import java.util.regex.Pattern;

@RestController
@RequestMapping("/api/v1/wallets")
public class WalletController {

    private static final Pattern TRACEPARENT_PATTERN =
            Pattern.compile("^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$");

    private final WalletLedgerService walletLedgerService;

    public WalletController(WalletLedgerService walletLedgerService) {
        this.walletLedgerService = walletLedgerService;
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('CUSTOMER', 'BANKER', 'ADMIN')")
    public ResponseEntity<WalletView> openWallet(
            @RequestHeader("Authorization") String authorization,
            @RequestHeader("DPoP") String dpop,
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader("traceparent") String traceparent,
            @RequestHeader(value = "X-Agent-Mandate-ID", required = false) String mandateId,
            @RequestBody OpenWalletCommand command) {
        requireFapiHeaders(authorization, dpop, interactionId, traceparent);
        WalletView view = walletLedgerService.openWallet(command, idempotencyKey, traceparent, mandateId);
        return ResponseEntity.status(HttpStatus.CREATED)
                .headers(tracingHeaders(interactionId, traceparent))
                .body(view);
    }

    @GetMapping("/{walletId}")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'BANKER', 'ADMIN')")
    public ResponseEntity<WalletView> getWallet(
            @PathVariable("walletId") String walletId,
            @RequestHeader("Authorization") String authorization,
            @RequestHeader("DPoP") String dpop,
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @RequestHeader("traceparent") String traceparent) {
        requireFapiHeaders(authorization, dpop, interactionId, traceparent);
        WalletView view = walletLedgerService.getWallet(walletId);
        return ResponseEntity.ok()
                .headers(tracingHeaders(interactionId, traceparent))
                .body(view);
    }

    @PostMapping("/{walletId}/top-ups")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'BANKER', 'ADMIN')")
    public ResponseEntity<WalletTxView> topUpWallet(
            @PathVariable("walletId") String walletId,
            @RequestHeader("Authorization") String authorization,
            @RequestHeader("DPoP") String dpop,
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader("traceparent") String traceparent,
            @RequestHeader(value = "X-Agent-Mandate-ID", required = false) String mandateId,
            @RequestBody TopUpWalletCommand command) {
        requireFapiHeaders(authorization, dpop, interactionId, traceparent);
        WalletTxView view = walletLedgerService.topUpWallet(walletId, command, idempotencyKey, traceparent, mandateId);
        return ResponseEntity.ok()
                .headers(tracingHeaders(interactionId, traceparent))
                .body(view);
    }

    @PostMapping("/{walletId}/checkout-payments")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'BANKER', 'ADMIN')")
    public ResponseEntity<SplitTenderView> payAtCheckout(
            @PathVariable("walletId") String walletId,
            @RequestHeader("Authorization") String authorization,
            @RequestHeader("DPoP") String dpop,
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader("traceparent") String traceparent,
            @RequestHeader(value = "X-Agent-Mandate-ID", required = false) String mandateId,
            @RequestBody CheckoutSplitTenderCommand command) {
        requireFapiHeaders(authorization, dpop, interactionId, traceparent);
        SplitTenderView view = walletLedgerService.payAtCheckout(walletId, command, idempotencyKey, traceparent, mandateId);
        return ResponseEntity.ok()
                .headers(tracingHeaders(interactionId, traceparent))
                .body(view);
    }

    @PostMapping("/{walletId}/refunds")
    @PreAuthorize("hasAnyRole('BANKER', 'ADMIN', 'LOAN_OFFICER')")
    public ResponseEntity<WalletTxView> refundToWallet(
            @PathVariable("walletId") String walletId,
            @RequestHeader("Authorization") String authorization,
            @RequestHeader("DPoP") String dpop,
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader("traceparent") String traceparent,
            @RequestHeader(value = "X-Agent-Mandate-ID", required = false) String mandateId,
            @RequestBody RefundWalletCommand command) {
        requireFapiHeaders(authorization, dpop, interactionId, traceparent);
        WalletTxView view = walletLedgerService.refundToWallet(walletId, command, idempotencyKey, traceparent, mandateId);
        return ResponseEntity.ok()
                .headers(tracingHeaders(interactionId, traceparent))
                .body(view);
    }

    private static void requireFapiHeaders(
            String authorization,
            String dpop,
            String interactionId,
            String traceparent) {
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
                    "traceparent must match W3C pattern ^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$");
        }
    }

    private static HttpHeaders tracingHeaders(String interactionId, String traceparent) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-FAPI-Interaction-ID", interactionId.trim());
        headers.set("traceparent", traceparent);
        return headers;
    }
}
