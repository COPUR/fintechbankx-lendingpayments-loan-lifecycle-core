package com.bank.loan.application.cardqr;

import com.bank.loan.application.wallet.IdempotencyConflictException;
import com.bank.loan.application.wallet.WalletMandatePort;
import com.bank.loan.application.wallet.WalletNotFoundException;
import com.bank.loan.application.wallet.WalletOutboxMessage;
import com.bank.loan.application.wallet.WalletOutboxPort;
import com.bank.loan.domain.cardqr.CashbackCampaignPolicy;
import com.bank.loan.domain.cardqr.CashbackGrant;
import com.bank.loan.domain.cardqr.CashbackRewardRepository;
import com.bank.loan.domain.cardqr.PosTransaction;
import com.bank.loan.domain.cardqr.PosTransactionRepository;
import com.bank.loan.domain.cardqr.VirtualCard;
import com.bank.loan.domain.cardqr.VirtualCardRepository;
import com.bank.loan.domain.wallet.WalletAccount;
import com.bank.loan.domain.wallet.WalletId;
import com.bank.loan.domain.wallet.WalletLedgerEntry;
import com.bank.loan.domain.wallet.WalletRepository;
import com.bank.loan.domain.wallet.WalletStatus;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Currency;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
@Transactional(noRollbackFor = {PosSettlementCompensatedException.class})
public class CardQrCashbackService {

    private static final String CE_SOURCE = "urn:bank:svc-ln-loan-lifecycle:cardqr";
    private static final Pattern IDEMPOTENCY_PATTERN = Pattern.compile("^[a-zA-Z0-9_-]{16,64}$");
    private static final Pattern TRACEPARENT_PATTERN =
            Pattern.compile("^00-(?!0{32})[0-9a-f]{32}-(?!0{16})[0-9a-f]{16}-[0-9a-f]{2}$");

    private final WalletRepository walletRepository;
    private final VirtualCardRepository cardRepository;
    private final PosTransactionRepository posRepository;
    private final CashbackRewardRepository cashbackRepository;
    private final PosAcquirerPort acquirerPort;
    private final WalletOutboxPort outboxPort;
    private final CardQrIdempotencyStore idempotencyStore;
    private final WalletMandatePort mandatePort;
    private final Clock clock;
    private final ObjectMapper objectMapper;
    private final CashbackCampaignPolicy campaignPolicy = CashbackCampaignPolicy.defaultRules();

    @Autowired
    public CardQrCashbackService(
            WalletRepository walletRepository,
            VirtualCardRepository cardRepository,
            PosTransactionRepository posRepository,
            CashbackRewardRepository cashbackRepository,
            PosAcquirerPort acquirerPort,
            WalletOutboxPort outboxPort,
            CardQrIdempotencyStore idempotencyStore,
            WalletMandatePort mandatePort,
            Clock clock,
            ObjectMapper objectMapper
    ) {
        this.walletRepository = Objects.requireNonNull(walletRepository);
        this.cardRepository = Objects.requireNonNull(cardRepository);
        this.posRepository = Objects.requireNonNull(posRepository);
        this.cashbackRepository = Objects.requireNonNull(cashbackRepository);
        this.acquirerPort = Objects.requireNonNull(acquirerPort);
        this.outboxPort = Objects.requireNonNull(outboxPort);
        this.idempotencyStore = Objects.requireNonNull(idempotencyStore);
        this.mandatePort = Objects.requireNonNull(mandatePort);
        this.clock = Objects.requireNonNull(clock);
        this.objectMapper = Objects.requireNonNull(objectMapper);
    }

    public CardQrCashbackService(
            WalletRepository walletRepository,
            VirtualCardRepository cardRepository,
            PosTransactionRepository posRepository,
            CashbackRewardRepository cashbackRepository,
            PosAcquirerPort acquirerPort,
            WalletOutboxPort outboxPort,
            CardQrIdempotencyStore idempotencyStore,
            WalletMandatePort mandatePort,
            Clock clock
    ) {
        this(
                walletRepository,
                cardRepository,
                posRepository,
                cashbackRepository,
                acquirerPort,
                outboxPort,
                idempotencyStore,
                mandatePort,
                clock,
                new ObjectMapper());
    }

    public CardQrCommandOutcome<CashbackRewardView> earnCashback(
            EarnCashbackCommand cmd,
            String idempotencyKey,
            String traceparent,
            String mandateId
    ) {
        requireValidIdempotencyKey(idempotencyKey);
        String validTraceparent = requireValidTraceparent(traceparent);
        String reqHash = idempotencyStore.hashCanonical(
                "EARN|" + cmd.walletId() + "|" + cmd.campaignId() + "|" + cmd.purchaseOrderId()
                        + "|" + cmd.purchaseAmountMinorUnits() + "|" + cmd.currency() + "|" + cmd.category());
        CardQrIdempotencyStore.Entry existing = idempotencyStore.find("EARN", idempotencyKey, reqHash);
        if (existing != null) {
            return new CardQrCommandOutcome<>((CashbackRewardView) existing.value(), true);
        }

        mandatePort.verifyAllowed(mandateId, "EARN_CASHBACK", cmd.purchaseAmountMinorUnits());
        if (cashbackRepository.findByWalletAndOrder(cmd.walletId(), cmd.purchaseOrderId()).isPresent()) {
            throw new IdempotencyConflictException(
                    "Cashback already granted for order " + cmd.purchaseOrderId());
        }

        WalletAccount wallet = loadWallet(cmd.walletId());
        Instant now = Instant.now(clock);
        CashbackCampaignPolicy.CashbackCalculation calc =
                campaignPolicy.calculate(cmd.category(), cmd.purchaseAmountMinorUnits());
        WalletLedgerEntry entry = wallet.creditCashback(
                cmd.campaignId(),
                cmd.purchaseOrderId(),
                calc.rewardMinorUnits(),
                Currency.getInstance(cmd.currency()),
                now);
        walletRepository.save(wallet);

        CashbackGrant grant = new CashbackGrant(
                entry.transactionId(),
                cmd.walletId(),
                cmd.campaignId(),
                cmd.purchaseOrderId(),
                calc.rewardMinorUnits(),
                0L,
                wallet.getCurrency(),
                calc.rateBps(),
                now);
        cashbackRepository.save(grant);

        String eventId = emitOutbox(
                "evt.wallet.reward-earned.v1",
                cmd.walletId(),
                validTraceparent,
                mandateId,
                now,
                new RewardEarnedOutboxPayload(
                        cmd.walletId(),
                        cmd.campaignId(),
                        cmd.purchaseOrderId(),
                        entry.transactionId(),
                        calc.rewardMinorUnits(),
                        wallet.getBalanceMinorUnits(),
                        cmd.currency(),
                        calc.rateBps()));

        CashbackRewardView view = new CashbackRewardView(
                entry.transactionId(),
                cmd.walletId(),
                cmd.campaignId(),
                cmd.purchaseOrderId(),
                calc.rewardMinorUnits(),
                grant.remainingMinorUnits(),
                wallet.getBalanceMinorUnits(),
                cmd.currency(),
                calc.rateBps(),
                eventId,
                now);
        idempotencyStore.saveSuccess("EARN", idempotencyKey, reqHash, view);
        return new CardQrCommandOutcome<>(view, false);
    }

    public CardQrCommandOutcome<CashbackRewardView> clawbackCashback(
            ClawbackCashbackCommand cmd,
            String idempotencyKey,
            String traceparent,
            String mandateId
    ) {
        requireValidIdempotencyKey(idempotencyKey);
        String validTraceparent = requireValidTraceparent(traceparent);
        String reqHash = idempotencyStore.hashCanonical(
                "CLAWBACK|" + cmd.walletId() + "|" + cmd.campaignId() + "|" + cmd.purchaseOrderId()
                        + "|" + cmd.clawbackAmountMinorUnits() + "|" + cmd.currency() + "|" + cmd.reason());
        CardQrIdempotencyStore.Entry existing = idempotencyStore.find("CLAWBACK", idempotencyKey, reqHash);
        if (existing != null) {
            return new CardQrCommandOutcome<>((CashbackRewardView) existing.value(), true);
        }

        mandatePort.verifyAllowed(mandateId, "CLAWBACK_CASHBACK", cmd.clawbackAmountMinorUnits());
        CashbackGrant grant = cashbackRepository.findByWalletAndOrder(cmd.walletId(), cmd.purchaseOrderId())
                .orElseThrow(() -> new CardNotFoundException(
                        "Cashback grant not found for order " + cmd.purchaseOrderId()));

        WalletAccount wallet = loadWallet(cmd.walletId());
        Instant now = Instant.now(clock);
        CashbackGrant updatedGrant = grant.withClawback(cmd.clawbackAmountMinorUnits(), now);
        WalletLedgerEntry entry = wallet.clawbackCashback(
                cmd.campaignId(),
                cmd.purchaseOrderId(),
                cmd.clawbackAmountMinorUnits(),
                Currency.getInstance(cmd.currency()),
                cmd.reason(),
                now);
        walletRepository.save(wallet);
        cashbackRepository.save(updatedGrant);

        String eventId = emitOutbox(
                "evt.wallet.reward-clawed-back.v1",
                cmd.walletId(),
                validTraceparent,
                mandateId,
                now,
                new RewardClawedBackOutboxPayload(
                        cmd.walletId(),
                        cmd.campaignId(),
                        cmd.purchaseOrderId(),
                        entry.transactionId(),
                        cmd.clawbackAmountMinorUnits(),
                        wallet.getBalanceMinorUnits(),
                        cmd.currency(),
                        cmd.reason()));

        CashbackRewardView view = new CashbackRewardView(
                entry.transactionId(),
                cmd.walletId(),
                cmd.campaignId(),
                cmd.purchaseOrderId(),
                cmd.clawbackAmountMinorUnits(),
                updatedGrant.remainingMinorUnits(),
                wallet.getBalanceMinorUnits(),
                cmd.currency(),
                updatedGrant.rateBps(),
                eventId,
                now);
        idempotencyStore.saveSuccess("CLAWBACK", idempotencyKey, reqHash, view);
        return new CardQrCommandOutcome<>(view, false);
    }

    public CardQrCommandOutcome<VirtualCardView> issueVirtualCard(
            IssueVirtualCardCommand cmd,
            String idempotencyKey,
            String traceparent,
            String mandateId
    ) {
        requireValidIdempotencyKey(idempotencyKey);
        String validTraceparent = requireValidTraceparent(traceparent);
        String reqHash = idempotencyStore.hashCanonical(
                "ISSUE_CARD|" + cmd.walletId() + "|" + cmd.cardholderAlias()
                        + "|" + cmd.perTxLimitMinorUnits() + "|" + cmd.dailyLimitMinorUnits());
        CardQrIdempotencyStore.Entry existing = idempotencyStore.find("ISSUE_CARD", idempotencyKey, reqHash);
        if (existing != null) {
            return new CardQrCommandOutcome<>((VirtualCardView) existing.value(), true);
        }

        mandatePort.verifyAllowed(mandateId, "ISSUE_VIRTUAL_CARD", cmd.dailyLimitMinorUnits());
        WalletAccount wallet = loadWallet(cmd.walletId());
        if (wallet.getStatus() != WalletStatus.ACTIVE) {
            throw new IllegalStateException("Cannot issue virtual card for non-ACTIVE wallet");
        }

        Instant now = Instant.now(clock);
        VirtualCard card = VirtualCard.issue(
                wallet.getId().getValue(),
                wallet.getCustomerId().getValue(),
                cmd.cardholderAlias(),
                wallet.getCurrency(),
                cmd.perTxLimitMinorUnits(),
                cmd.dailyLimitMinorUnits(),
                now);
        cardRepository.save(card);

        emitOutbox(
                "evt.card.issued.v1",
                card.getCardId(),
                validTraceparent,
                mandateId,
                now,
                new VirtualCardIssuedOutboxPayload(
                        card.getCardId(),
                        card.getWalletId(),
                        card.getCustomerRef(),
                        card.getTokenizedPanHash(),
                        card.getMaskedPan(),
                        card.getCurrency().getCurrencyCode(),
                        card.getPerTxLimitMinorUnits(),
                        card.getDailyLimitMinorUnits()));

        VirtualCardView view = toCardView(card);
        idempotencyStore.saveSuccess("ISSUE_CARD", idempotencyKey, reqHash, view);
        return new CardQrCommandOutcome<>(view, false);
    }

    public CardQrCommandOutcome<VirtualCardView> freezeVirtualCard(
            String cardId,
            FreezeVirtualCardCommand cmd,
            String idempotencyKey,
            String traceparent,
            String mandateId
    ) {
        requireValidIdempotencyKey(idempotencyKey);
        String validTraceparent = requireValidTraceparent(traceparent);
        String reqHash = idempotencyStore.hashCanonical("FREEZE_CARD|" + cardId + "|" + cmd.reason());
        CardQrIdempotencyStore.Entry existing = idempotencyStore.find("FREEZE_CARD", idempotencyKey, reqHash);
        if (existing != null) {
            return new CardQrCommandOutcome<>((VirtualCardView) existing.value(), true);
        }

        mandatePort.verifyAllowed(mandateId, "FREEZE_VIRTUAL_CARD", 0L);
        VirtualCard card = loadCard(cardId);
        Instant now = Instant.now(clock);
        card.freeze(cmd.reason(), now);
        cardRepository.save(card);

        emitOutbox(
                "evt.card.frozen.v1",
                card.getCardId(),
                validTraceparent,
                mandateId,
                now,
                new VirtualCardFrozenOutboxPayload(card.getCardId(), card.getWalletId(), cmd.reason()));

        VirtualCardView view = toCardView(card);
        idempotencyStore.saveSuccess("FREEZE_CARD", idempotencyKey, reqHash, view);
        return new CardQrCommandOutcome<>(view, false);
    }

    public CardQrCommandOutcome<PosPaymentView> authorizePosPayment(
            AuthorizePosPaymentCommand cmd,
            String idempotencyKey,
            String traceparent,
            String mandateId
    ) {
        requireValidIdempotencyKey(idempotencyKey);
        String validTraceparent = requireValidTraceparent(traceparent);
        String reqHash = idempotencyStore.hashCanonical(
                "POS_AUTH|" + cmd.cardId() + "|" + cmd.merchantId() + "|" + cmd.terminalId()
                        + "|" + cmd.mcc() + "|" + cmd.rail() + "|" + cmd.qrPayload()
                        + "|" + cmd.amountMinorUnits() + "|" + cmd.currency());
        CardQrIdempotencyStore.Entry existing = idempotencyStore.find("POS_AUTH", idempotencyKey, reqHash);
        if (existing != null) {
            return new CardQrCommandOutcome<>((PosPaymentView) existing.value(), true);
        }

        mandatePort.verifyAllowed(mandateId, "POS_AUTHORIZE", cmd.amountMinorUnits());
        VirtualCard card = loadCard(cmd.cardId());
        WalletAccount wallet = loadWallet(card.getWalletId());
        if (wallet.getBalanceMinorUnits() < cmd.amountMinorUnits()) {
            throw new IllegalStateException("Insufficient wallet balance for POS authorization");
        }

        Instant now = Instant.now(clock);
        Currency ccy = Currency.getInstance(cmd.currency());
        card.authorizePosSpend(cmd.amountMinorUnits(), ccy, now);
        PosTransaction tx = PosTransaction.authorize(
                card.getCardId(),
                wallet.getId().getValue(),
                cmd.merchantId(),
                cmd.terminalId(),
                cmd.mcc(),
                cmd.rail(),
                cmd.qrPayload(),
                cmd.amountMinorUnits(),
                ccy,
                now);
        acquirerPort.authorizeAtPos(
                tx.getTxId(), card.getTokenizedPanHash(), cmd.amountMinorUnits(), cmd.rail().name());
        cardRepository.save(card);
        posRepository.save(tx);

        String eventId = emitOutbox(
                "evt.card.pos-authorised.v1",
                tx.getTxId(),
                validTraceparent,
                mandateId,
                now,
                new PosAuthorisedOutboxPayload(
                        tx.getTxId(),
                        tx.getCardId(),
                        tx.getWalletId(),
                        tx.getMerchantId(),
                        tx.getTerminalId(),
                        tx.getMcc(),
                        tx.getRail().name(),
                        tx.getAuthorizedAmountMinorUnits(),
                        tx.getCurrency().getCurrencyCode()));

        PosPaymentView view = toPosView(tx, eventId);
        idempotencyStore.saveSuccess("POS_AUTH", idempotencyKey, reqHash, view);
        return new CardQrCommandOutcome<>(view, false);
    }

    @Transactional(noRollbackFor = {PosSettlementCompensatedException.class})
    public CardQrCommandOutcome<PosPaymentView> capturePosPayment(
            String txId,
            CapturePosPaymentCommand cmd,
            String idempotencyKey,
            String traceparent,
            String mandateId
    ) {
        requireValidIdempotencyKey(idempotencyKey);
        String validTraceparent = requireValidTraceparent(traceparent);
        String reqHash = idempotencyStore.hashCanonical(
                "POS_CAP|" + txId + "|" + cmd.captureAmountMinorUnits() + "|" + cmd.settlementRef());
        CardQrIdempotencyStore.Entry existing = idempotencyStore.find("POS_CAP", idempotencyKey, reqHash);
        if (existing != null) {
            if (existing.compensatedFailureMessage() != null) {
                throw new PosSettlementCompensatedException(existing.compensatedFailureMessage());
            }
            return new CardQrCommandOutcome<>((PosPaymentView) existing.value(), true);
        }

        mandatePort.verifyAllowed(mandateId, "POS_CAPTURE", cmd.captureAmountMinorUnits());
        PosTransaction tx = posRepository.findById(txId)
                .orElseThrow(() -> new PosTransactionNotFoundException("POS transaction not found: " + txId));
        VirtualCard card = loadCard(tx.getCardId());
        WalletAccount wallet = loadWallet(tx.getWalletId());
        Instant now = Instant.now(clock);

        tx.capture(cmd.captureAmountMinorUnits(), cmd.settlementRef(), now);
        WalletLedgerEntry debitEntry = wallet.debitForPosSettlement(
                tx.getTxId(),
                cmd.captureAmountMinorUnits(),
                tx.getCurrency(),
                tx.getMerchantId(),
                tx.getRail().name(),
                now);

        try {
            acquirerPort.captureAtPos(tx.getTxId(), cmd.captureAmountMinorUnits(), cmd.settlementRef());
        } catch (PosAcquirerException ex) {
            String reason = "POS acquirer settlement failed; wallet debit and card hold released: " + ex.getMessage();
            wallet.creditPosRollbackCompensation(
                    tx.getTxId(), cmd.captureAmountMinorUnits(), tx.getCurrency(), reason, now);
            card.releaseDailyHold(tx.getAuthorizedAmountMinorUnits(), now);
            tx.compensateRollback(reason, now);
            walletRepository.save(wallet);
            cardRepository.save(card);
            posRepository.save(tx);

            emitOutbox(
                    "evt.card.pos-settlement-compensated.v1",
                    tx.getTxId(),
                    validTraceparent,
                    mandateId,
                    now,
                    new PosCompensatedOutboxPayload(
                            tx.getTxId(),
                            tx.getCardId(),
                            tx.getWalletId(),
                            tx.getAuthorizedAmountMinorUnits(),
                            tx.getCurrency().getCurrencyCode(),
                            reason));
            idempotencyStore.saveCompensatedFailure("POS_CAP", idempotencyKey, reqHash, reason);
            throw new PosSettlementCompensatedException(reason);
        }

        long unusedHold = tx.getAuthorizedAmountMinorUnits() - cmd.captureAmountMinorUnits();
        if (unusedHold > 0L) {
            card.releaseDailyHold(unusedHold, now);
        }
        walletRepository.save(wallet);
        cardRepository.save(card);
        posRepository.save(tx);

        String eventId = emitOutbox(
                "evt.card.pos-captured.v1",
                tx.getTxId(),
                validTraceparent,
                mandateId,
                now,
                new PosCapturedOutboxPayload(
                        tx.getTxId(),
                        tx.getCardId(),
                        tx.getWalletId(),
                        debitEntry.transactionId(),
                        cmd.captureAmountMinorUnits(),
                        wallet.getBalanceMinorUnits(),
                        tx.getCurrency().getCurrencyCode(),
                        cmd.settlementRef()));

        PosPaymentView view = toPosView(tx, eventId);
        idempotencyStore.saveSuccess("POS_CAP", idempotencyKey, reqHash, view);
        return new CardQrCommandOutcome<>(view, false);
    }

    private WalletAccount loadWallet(String walletId) {
        return walletRepository.findById(WalletId.of(walletId))
                .orElseThrow(() -> new WalletNotFoundException("Wallet not found: " + walletId));
    }

    private VirtualCard loadCard(String cardId) {
        return cardRepository.findById(cardId)
                .orElseThrow(() -> new CardNotFoundException("Virtual card not found: " + cardId));
    }

    private String emitOutbox(
            String ceType,
            String partitionKey,
            String traceparent,
            String mandateId,
            Instant now,
            Object payload
    ) {
        String eventId = UUID.randomUUID().toString();
        outboxPort.enqueue(new WalletOutboxMessage(
                eventId,
                ceType,
                CE_SOURCE,
                now,
                traceparent,
                mandateId,
                partitionKey,
                serializeJson(payload)));
        return eventId;
    }

    private String serializeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize CloudEvent payload", ex);
        }
    }

    private static void requireValidIdempotencyKey(String key) {
        if (key == null || !IDEMPOTENCY_PATTERN.matcher(key.trim()).matches()) {
            throw new IllegalArgumentException(
                    "Idempotency-Key header is required and must match ^[a-zA-Z0-9_-]{16,64}$");
        }
    }

    private static String requireValidTraceparent(String traceparent) {
        if (traceparent == null || !TRACEPARENT_PATTERN.matcher(traceparent.trim()).matches()) {
            throw new IllegalArgumentException(
                    "traceparent must be a valid non-zero W3C traceparent header");
        }
        return traceparent.trim();
    }

    private static VirtualCardView toCardView(VirtualCard card) {
        return new VirtualCardView(
                card.getCardId(),
                card.getWalletId(),
                card.getCustomerRef(),
                card.getCardholderAlias(),
                card.getTokenizedPanHash(),
                card.getMaskedPan(),
                card.getCurrency().getCurrencyCode(),
                card.getPerTxLimitMinorUnits(),
                card.getDailyLimitMinorUnits(),
                card.getDailySpentMinorUnits(),
                card.getStatus(),
                card.getEmvTokenStatus(),
                card.getUpdatedAt());
    }

    private static PosPaymentView toPosView(PosTransaction tx, String outboxEventId) {
        return new PosPaymentView(
                tx.getTxId(),
                tx.getCardId(),
                tx.getWalletId(),
                tx.getMerchantId(),
                tx.getTerminalId(),
                tx.getRail(),
                tx.getAuthorizedAmountMinorUnits(),
                tx.getCapturedAmountMinorUnits(),
                tx.getCurrency().getCurrencyCode(),
                tx.getStatus(),
                tx.getCompensationReason(),
                outboxEventId,
                tx.getUpdatedAt());
    }

    private record RewardEarnedOutboxPayload(
            String walletId,
            String campaignId,
            String purchaseOrderId,
            String rewardTxId,
            long rewardMinorUnits,
            long balanceAfterMinorUnits,
            String currency,
            int rateBps
    ) {
    }

    private record RewardClawedBackOutboxPayload(
            String walletId,
            String campaignId,
            String purchaseOrderId,
            String rewardTxId,
            long clawbackMinorUnits,
            long balanceAfterMinorUnits,
            String currency,
            String reason
    ) {
    }

    private record VirtualCardIssuedOutboxPayload(
            String cardId,
            String walletId,
            String customerRef,
            String tokenizedPanHash,
            String maskedPan,
            String currency,
            long perTxLimitMinorUnits,
            long dailyLimitMinorUnits
    ) {
    }

    private record VirtualCardFrozenOutboxPayload(String cardId, String walletId, String reason) {
    }

    private record PosAuthorisedOutboxPayload(
            String txId,
            String cardId,
            String walletId,
            String merchantId,
            String terminalId,
            String mcc,
            String rail,
            long amountMinorUnits,
            String currency
    ) {
    }

    private record PosCapturedOutboxPayload(
            String txId,
            String cardId,
            String walletId,
            String walletTxId,
            long capturedMinorUnits,
            long balanceAfterMinorUnits,
            String currency,
            String settlementRef
    ) {
    }

    private record PosCompensatedOutboxPayload(
            String txId,
            String cardId,
            String walletId,
            long releasedMinorUnits,
            String currency,
            String reason
    ) {
    }
}
