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
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/wallets")
public class WalletController {

    private final WalletLedgerService walletLedgerService;

    public WalletController(WalletLedgerService walletLedgerService) {
        this.walletLedgerService = walletLedgerService;
    }

    @PostMapping
    public ResponseEntity<WalletView> openWallet(
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader(value = "traceparent", required = false) String traceparent,
            @RequestHeader(value = "X-Agent-Mandate-ID", required = false) String mandateId,
            @RequestBody OpenWalletCommand command) {
        WalletView view = walletLedgerService.openWallet(command, idempotencyKey, traceparent, mandateId);
        return ResponseEntity.status(HttpStatus.CREATED)
                .headers(tracingHeaders(interactionId, traceparent))
                .body(view);
    }

    @GetMapping("/{walletId}")
    public ResponseEntity<WalletView> getWallet(
            @PathVariable("walletId") String walletId,
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @RequestHeader(value = "traceparent", required = false) String traceparent) {
        WalletView view = walletLedgerService.getWallet(walletId);
        return ResponseEntity.ok()
                .headers(tracingHeaders(interactionId, traceparent))
                .body(view);
    }

    @PostMapping("/{walletId}/top-ups")
    public ResponseEntity<WalletTxView> topUpWallet(
            @PathVariable("walletId") String walletId,
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader(value = "traceparent", required = false) String traceparent,
            @RequestHeader(value = "X-Agent-Mandate-ID", required = false) String mandateId,
            @RequestBody TopUpWalletCommand command) {
        WalletTxView view = walletLedgerService.topUpWallet(walletId, command, idempotencyKey, traceparent, mandateId);
        return ResponseEntity.ok()
                .headers(tracingHeaders(interactionId, traceparent))
                .body(view);
    }

    @PostMapping("/{walletId}/checkout-payments")
    public ResponseEntity<SplitTenderView> payAtCheckout(
            @PathVariable("walletId") String walletId,
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader(value = "traceparent", required = false) String traceparent,
            @RequestHeader(value = "X-Agent-Mandate-ID", required = false) String mandateId,
            @RequestBody CheckoutSplitTenderCommand command) {
        SplitTenderView view = walletLedgerService.payAtCheckout(walletId, command, idempotencyKey, traceparent, mandateId);
        return ResponseEntity.ok()
                .headers(tracingHeaders(interactionId, traceparent))
                .body(view);
    }

    @PostMapping("/{walletId}/refunds")
    public ResponseEntity<WalletTxView> refundToWallet(
            @PathVariable("walletId") String walletId,
            @RequestHeader("X-FAPI-Interaction-ID") String interactionId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader(value = "traceparent", required = false) String traceparent,
            @RequestHeader(value = "X-Agent-Mandate-ID", required = false) String mandateId,
            @RequestBody RefundWalletCommand command) {
        WalletTxView view = walletLedgerService.refundToWallet(walletId, command, idempotencyKey, traceparent, mandateId);
        return ResponseEntity.ok()
                .headers(tracingHeaders(interactionId, traceparent))
                .body(view);
    }

    private static HttpHeaders tracingHeaders(String interactionId, String traceparent) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-FAPI-Interaction-ID", interactionId);
        if (traceparent != null && !traceparent.isBlank()) {
            headers.set("traceparent", traceparent);
        }
        return headers;
    }
}
