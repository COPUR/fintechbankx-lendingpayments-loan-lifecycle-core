package com.bank.loan.application.wallet;

import com.bank.loan.domain.wallet.SplitTenderAllocation;
import com.bank.loan.domain.wallet.WalletAccount;
import com.bank.loan.domain.wallet.WalletId;
import com.bank.loan.domain.wallet.WalletLedgerEntry;
import com.bank.loan.domain.wallet.WalletRepository;
import com.bank.shared.kernel.domain.CustomerId;
import com.bank.shared.kernel.domain.DomainEvent;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

@Service
@Transactional
public class WalletLedgerService {

    private static final String CE_SOURCE = "urn:bank:svc-ln-loan-lifecycle:wallet";
    private static final String DEFAULT_TRACEPARENT = "00-00000000000000000000000000000000-0000000000000001-01";
    private static final Pattern IDEMPOTENCY_PATTERN = Pattern.compile("^[a-zA-Z0-9_-]{16,64}$");

    private final WalletRepository walletRepository;
    private final WalletOutboxPort outboxPort;
    private final WalletIdempotencyPort idempotencyPort;
    private final WalletMandatePort mandatePort;
    private final Clock clock;

    @Autowired
    public WalletLedgerService(
            WalletRepository walletRepository,
            WalletOutboxPort outboxPort,
            WalletIdempotencyPort idempotencyPort,
            WalletMandatePort mandatePort) {
        this(walletRepository, outboxPort, idempotencyPort, mandatePort, Clock.systemUTC());
    }

    public WalletLedgerService(
            WalletRepository walletRepository,
            WalletOutboxPort outboxPort,
            WalletIdempotencyPort idempotencyPort,
            WalletMandatePort mandatePort,
            Clock clock) {
        this.walletRepository = Objects.requireNonNull(walletRepository, "walletRepository must not be null");
        this.outboxPort = Objects.requireNonNull(outboxPort, "outboxPort must not be null");
        this.idempotencyPort = Objects.requireNonNull(idempotencyPort, "idempotencyPort must not be null");
        this.mandatePort = Objects.requireNonNull(mandatePort, "mandatePort must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    public WalletView openWallet(
            OpenWalletCommand cmd,
            String idempotencyKey,
            String traceparent,
            String mandateId) {
        Objects.requireNonNull(cmd, "OpenWalletCommand must not be null");
        requireValidIdempotencyKey(idempotencyKey);
        String requestHash = idempotencyPort.hashPayload(
                "OPEN|" + cmd.customerRef() + "|" + cmd.kycLevel() + "|" + cmd.currency());
        Optional<WalletView> replay = idempotencyPort.findReplay(idempotencyKey, requestHash, WalletView.class);
        if (replay.isPresent()) {
            return replay.get();
        }

        mandatePort.verifyAllowed(mandateId, "OPEN_WALLET", 0L);

        Instant now = Instant.now(clock);
        WalletId walletId = WalletId.generate();
        WalletAccount wallet = WalletAccount.open(
                walletId,
                CustomerId.of(cmd.customerRef()),
                cmd.kycLevel(),
                parseCurrency(cmd.currency()),
                now);
        walletRepository.save(wallet);

        String payload = String.format(
                "{\"walletId\":\"%s\",\"customerRef\":\"%s\",\"kycLevel\":\"%s\",\"currency\":\"%s\"}",
                escapeJson(walletId.getValue()),
                escapeJson(wallet.getCustomerId().getValue()),
                wallet.getKycLevel().name(),
                wallet.getCurrency().getCurrencyCode());
        publishEvents(wallet, traceparent, mandateId, payload);

        WalletView view = toWalletView(wallet);
        idempotencyPort.save(idempotencyKey, requestHash, view);
        return view;
    }

    @Transactional(readOnly = true)
    public WalletView getWallet(String walletId) {
        WalletAccount wallet = loadWallet(walletId);
        return toWalletView(wallet);
    }

    public WalletTxView topUpWallet(
            String walletId,
            TopUpWalletCommand cmd,
            String idempotencyKey,
            String traceparent,
            String mandateId) {
        Objects.requireNonNull(cmd, "TopUpWalletCommand must not be null");
        requireValidIdempotencyKey(idempotencyKey);
        String requestHash = idempotencyPort.hashPayload(
                "TOPUP|" + walletId + "|" + cmd.amountMinorUnits() + "|" + cmd.currency()
                        + "|" + cmd.rail() + "|" + cmd.railReference());
        Optional<WalletTxView> replay = idempotencyPort.findReplay(idempotencyKey, requestHash, WalletTxView.class);
        if (replay.isPresent()) {
            return replay.get();
        }

        mandatePort.verifyAllowed(mandateId, "TOP_UP", cmd.amountMinorUnits());
        WalletAccount wallet = loadWallet(walletId);

        Instant now = Instant.now(clock);
        WalletLedgerEntry entry = wallet.topUp(
                cmd.amountMinorUnits(),
                parseCurrency(cmd.currency()),
                cmd.rail(),
                cmd.railReference(),
                now);
        walletRepository.save(wallet);

        String payload = String.format(
                "{\"walletId\":\"%s\",\"transactionId\":\"%s\",\"amountMinorUnits\":%d,\"balanceAfterMinorUnits\":%d,\"currency\":\"%s\",\"rail\":\"%s\"}",
                escapeJson(walletId),
                escapeJson(entry.transactionId()),
                entry.amountMinorUnits(),
                entry.balanceAfterMinorUnits(),
                entry.currency().getCurrencyCode(),
                entry.rail());
        String outboxEventId = publishEvents(wallet, traceparent, mandateId, payload);

        WalletTxView view = new WalletTxView(
                walletId,
                entry.transactionId(),
                entry.entryType().name(),
                entry.amountMinorUnits(),
                entry.balanceAfterMinorUnits(),
                entry.currency().getCurrencyCode(),
                outboxEventId,
                entry.occurredAt());
        idempotencyPort.save(idempotencyKey, requestHash, view);
        return view;
    }

    public SplitTenderView payAtCheckout(
            String walletId,
            CheckoutSplitTenderCommand cmd,
            String idempotencyKey,
            String traceparent,
            String mandateId) {
        Objects.requireNonNull(cmd, "CheckoutSplitTenderCommand must not be null");
        requireValidIdempotencyKey(idempotencyKey);
        String requestHash = idempotencyPort.hashPayload(
                "PAY|" + walletId + "|" + cmd.orderId() + "|" + cmd.orderTotalMinorUnits()
                        + "|" + cmd.currency() + "|" + cmd.maxCardFallbackMinorUnits()
                        + "|" + cmd.maxShoppingCreditMinorUnits());
        Optional<SplitTenderView> replay = idempotencyPort.findReplay(idempotencyKey, requestHash, SplitTenderView.class);
        if (replay.isPresent()) {
            return replay.get();
        }

        mandatePort.verifyAllowed(mandateId, "CHECKOUT_PAYMENT", cmd.orderTotalMinorUnits());
        WalletAccount wallet = loadWallet(walletId);

        Instant now = Instant.now(clock);
        SplitTenderAllocation allocation = wallet.payWithSplitTender(
                cmd.orderId(),
                cmd.orderTotalMinorUnits(),
                parseCurrency(cmd.currency()),
                cmd.maxCardFallbackMinorUnits(),
                cmd.maxShoppingCreditMinorUnits(),
                now);
        walletRepository.save(wallet);

        String payload = String.format(
                "{\"walletId\":\"%s\",\"orderId\":\"%s\",\"orderTotalMinorUnits\":%d,\"walletDebitedMinorUnits\":%d,\"cardFallbackMinorUnits\":%d,\"shoppingCreditMinorUnits\":%d,\"balanceAfterMinorUnits\":%d,\"currency\":\"%s\"}",
                escapeJson(walletId),
                escapeJson(allocation.orderId()),
                allocation.orderTotalMinorUnits(),
                allocation.walletDebitedMinorUnits(),
                allocation.cardFallbackMinorUnits(),
                allocation.shoppingCreditMinorUnits(),
                wallet.getBalanceMinorUnits(),
                allocation.currency().getCurrencyCode());
        String outboxEventId = publishEvents(wallet, traceparent, mandateId, payload);

        SplitTenderView view = new SplitTenderView(
                walletId,
                allocation.orderId(),
                allocation.orderTotalMinorUnits(),
                allocation.walletDebitedMinorUnits(),
                allocation.cardFallbackMinorUnits(),
                allocation.shoppingCreditMinorUnits(),
                wallet.getBalanceMinorUnits(),
                allocation.currency().getCurrencyCode(),
                outboxEventId,
                now);
        idempotencyPort.save(idempotencyKey, requestHash, view);
        return view;
    }

    public WalletTxView refundToWallet(
            String walletId,
            RefundWalletCommand cmd,
            String idempotencyKey,
            String traceparent,
            String mandateId) {
        Objects.requireNonNull(cmd, "RefundWalletCommand must not be null");
        requireValidIdempotencyKey(idempotencyKey);
        String requestHash = idempotencyPort.hashPayload(
                "REFUND|" + walletId + "|" + cmd.originalOrderId() + "|" + cmd.refundAmountMinorUnits()
                        + "|" + cmd.currency() + "|" + cmd.reason());
        Optional<WalletTxView> replay = idempotencyPort.findReplay(idempotencyKey, requestHash, WalletTxView.class);
        if (replay.isPresent()) {
            return replay.get();
        }

        mandatePort.verifyAllowed(mandateId, "REFUND", cmd.refundAmountMinorUnits());
        WalletAccount wallet = loadWallet(walletId);

        Instant now = Instant.now(clock);
        WalletLedgerEntry entry = wallet.refundToWallet(
                cmd.originalOrderId(),
                cmd.refundAmountMinorUnits(),
                parseCurrency(cmd.currency()),
                cmd.reason(),
                now);
        walletRepository.save(wallet);

        String payload = String.format(
                "{\"walletId\":\"%s\",\"transactionId\":\"%s\",\"originalOrderId\":\"%s\",\"amountMinorUnits\":%d,\"balanceAfterMinorUnits\":%d,\"currency\":\"%s\"}",
                escapeJson(walletId),
                escapeJson(entry.transactionId()),
                escapeJson(cmd.originalOrderId()),
                entry.amountMinorUnits(),
                entry.balanceAfterMinorUnits(),
                entry.currency().getCurrencyCode());
        String outboxEventId = publishEvents(wallet, traceparent, mandateId, payload);

        WalletTxView view = new WalletTxView(
                walletId,
                entry.transactionId(),
                entry.entryType().name(),
                entry.amountMinorUnits(),
                entry.balanceAfterMinorUnits(),
                entry.currency().getCurrencyCode(),
                outboxEventId,
                entry.occurredAt());
        idempotencyPort.save(idempotencyKey, requestHash, view);
        return view;
    }

    private WalletAccount loadWallet(String walletId) {
        if (walletId == null || walletId.isBlank()) {
            throw new IllegalArgumentException("walletId must not be blank");
        }
        return walletRepository.findById(WalletId.of(walletId))
                .orElseThrow(() -> new WalletNotFoundException("Wallet not found: " + walletId));
    }

    private String publishEvents(WalletAccount wallet, String traceparent, String mandateId, String payloadJson) {
        String normalizedTraceparent = (traceparent == null || traceparent.isBlank()) ? DEFAULT_TRACEPARENT : traceparent;
        List<DomainEvent> events = wallet.getDomainEvents();
        String lastEventId = null;
        for (DomainEvent event : events) {
            lastEventId = event.getEventId();
            outboxPort.enqueue(new WalletOutboxMessage(
                    event.getEventId(),
                    event.getEventType(),
                    CE_SOURCE,
                    event.getOccurredOn(),
                    normalizedTraceparent,
                    mandateId,
                    wallet.getId().getValue(),
                    payloadJson));
        }
        wallet.clearDomainEvents();
        return lastEventId;
    }

    private static WalletView toWalletView(WalletAccount wallet) {
        return new WalletView(
                wallet.getId().getValue(),
                wallet.getCustomerId().getValue(),
                wallet.getKycLevel(),
                wallet.getStatus(),
                wallet.getBalanceMinorUnits(),
                wallet.getCurrency().getCurrencyCode(),
                wallet.getEntries().size(),
                wallet.getUpdatedAt());
    }

    private static void requireValidIdempotencyKey(String idempotencyKey) {
        if (idempotencyKey == null || !IDEMPOTENCY_PATTERN.matcher(idempotencyKey).matches()) {
            throw new IllegalArgumentException("Idempotency-Key must match ^[a-zA-Z0-9_-]{16,64}$");
        }
    }

    private static Currency parseCurrency(String currencyCode) {
        if (currencyCode == null || currencyCode.isBlank()) {
            throw new IllegalArgumentException("Currency code must not be blank");
        }
        return Currency.getInstance(currencyCode.trim().toUpperCase());
    }

    private static String escapeJson(String value) {
        return value == null ? "" : value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
