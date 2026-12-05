package com.bank.loan.application.cardqr;

import com.bank.loan.application.wallet.IdempotencyConflictException;
import com.bank.loan.application.wallet.OpenWalletCommand;
import com.bank.loan.application.wallet.TopUpWalletCommand;
import com.bank.loan.application.wallet.WalletIdempotencyPort;
import com.bank.loan.application.wallet.WalletLedgerService;
import com.bank.loan.application.wallet.WalletMandatePort;
import com.bank.loan.application.wallet.WalletOutboxMessage;
import com.bank.loan.application.wallet.WalletOutboxPort;
import com.bank.loan.application.wallet.WalletView;
import com.bank.loan.domain.cardqr.CashbackCategory;
import com.bank.loan.domain.cardqr.PosRail;
import com.bank.loan.domain.cardqr.PosTransactionStatus;
import com.bank.loan.domain.cardqr.VirtualCardStatus;
import com.bank.loan.domain.wallet.KycLevel;
import com.bank.loan.domain.wallet.TopUpRail;
import com.bank.loan.domain.wallet.WalletAccount;
import com.bank.loan.domain.wallet.WalletId;
import com.bank.loan.domain.wallet.WalletRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Method;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CardQrCashbackServiceTest {

    private static final String TRACE = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
    private static final String MANDATE = "MND-LN15-16";

    private MutableClock clock;
    private List<WalletOutboxMessage> outbox;
    private WalletLedgerService walletService;
    private CardQrCashbackService service;
    private AtomicBoolean failAcquirerCapture;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2026-12-05T08:00:00Z"));
        outbox = new ArrayList<>();
        failAcquirerCapture = new AtomicBoolean(false);
        WalletRepository walletRepo = new InMemoryWalletRepo();
        WalletOutboxPort outboxPort = outbox::add;
        CardQrIdempotencyStore idempotencyStore = new CardQrIdempotencyStore(clock);
        WalletMandatePort mandatePort = (m, op, amt) -> { };
        PosAcquirerPort acquirerPort = new PosAcquirerPort() {
            @Override
            public void authorizeAtPos(String txId, String tokenizedPanHash, long amountMinor, String rail) {
            }

            @Override
            public void captureAtPos(String txId, long amountMinor, String settlementRef) {
                if (failAcquirerCapture.get()) {
                    throw new PosAcquirerException("BKM POS acquirer timeout");
                }
            }
        };

        walletService = new WalletLedgerService(
                walletRepo, outboxPort, new SimpleIdemPort(), mandatePort, clock);
        service = new CardQrCashbackService(
                walletRepo,
                new InMemoryCardRepo(),
                new InMemoryPosTxRepo(),
                new InMemoryCashbackRepo(),
                acquirerPort,
                outboxPort,
                idempotencyStore,
                mandatePort,
                clock);
    }

    @Test
    void earnClawbackReplay24hAndDuplicateOrderGuardsWorkCleanly() {
        WalletView wallet = walletService.openWallet(
                new OpenWalletCommand("CUST-CB-HTTP", KycLevel.VERIFIED, "TRY"),
                "idem-wallet-open-1001", TRACE, MANDATE);

        EarnCashbackCommand earnCmd = new EarnCashbackCommand(
                wallet.walletId(), "CAMP-EV-26", "ORD-9001", 100_000L, "TRY", CashbackCategory.EV_MARKETPLACE);
        CardQrCommandOutcome<CashbackRewardView> earned = service.earnCashback(
                earnCmd, "idem-cashback-earn-01", TRACE, MANDATE);
        assertThat(earned.replayed()).isFalse();
        assertThat(earned.value().rewardMinorUnits()).isEqualTo(5_000L);
        assertThat(earned.value().walletBalanceAfterMinorUnits()).isEqualTo(5_000L);

        // Idempotent replay within 24h returns same view without double credit
        CardQrCommandOutcome<CashbackRewardView> replayed = service.earnCashback(
                earnCmd, "idem-cashback-earn-01", TRACE, MANDATE);
        assertThat(replayed.replayed()).isTrue();
        assertThat(walletService.getWallet(wallet.walletId()).balanceMinorUnits()).isEqualTo(5_000L);

        // Mismatched payload with same Idempotency-Key throws 409 conflict
        assertThatThrownBy(() -> service.earnCashback(
                new EarnCashbackCommand(
                        wallet.walletId(), "CAMP-EV-26", "ORD-9002", 200_000L, "TRY", CashbackCategory.GROCERY),
                "idem-cashback-earn-01", TRACE, MANDATE))
                .isInstanceOf(IdempotencyConflictException.class);

        // Partial clawback debits wallet and leaves remaining order reward
        CashbackRewardView clawed = service.clawbackCashback(
                new ClawbackCashbackCommand(
                        wallet.walletId(), "CAMP-EV-26", "ORD-9001", 2_000L, "TRY", "Item returned"),
                "idem-cashback-claw-01", TRACE, MANDATE).value();
        assertThat(clawed.remainingOrderRewardMinorUnits()).isEqualTo(3_000L);
        assertThat(clawed.walletBalanceAfterMinorUnits()).isEqualTo(3_000L);

        // Past 24h TTL expires cached idempotency receipt; same orderId under new execution fails duplicate guard
        clock.advance(Duration.ofHours(25));
        assertThatThrownBy(() -> service.earnCashback(
                earnCmd, "idem-cashback-earn-01", TRACE, MANDATE))
                .isInstanceOf(IdempotencyConflictException.class);
    }

    @Test
    void virtualCardPosCaptureAndSettlementFailureCompensationPersistWithoutRollback() throws Exception {
        Method captureMethod = CardQrCashbackService.class.getMethod(
                "capturePosPayment", String.class, CapturePosPaymentCommand.class,
                String.class, String.class, String.class);
        Transactional txAttr = captureMethod.getAnnotation(Transactional.class);
        if (txAttr == null) {
            txAttr = CardQrCashbackService.class.getAnnotation(Transactional.class);
        }
        assertThat(txAttr).isNotNull();
        assertThat(List.of(txAttr.noRollbackFor())).contains(PosSettlementCompensatedException.class);

        WalletView wallet = walletService.openWallet(
                new OpenWalletCommand("CUST-POS-APP", KycLevel.VERIFIED, "TRY"),
                "idem-wallet-open-2002", TRACE, MANDATE);
        walletService.topUpWallet(
                wallet.walletId(),
                new TopUpWalletCommand(50_000L, "TRY", TopUpRail.BANK_TRANSFER, "wire-2002"),
                "idem-wallet-topup-2002", TRACE, MANDATE);

        VirtualCardView card = service.issueVirtualCard(
                new IssueVirtualCardCommand(wallet.walletId(), "Shopper Card", 40_000L, 60_000L),
                "idem-vcard-issue-2002", TRACE, MANDATE).value();
        assertThat(card.status()).isEqualTo(VirtualCardStatus.ACTIVE);

        PosPaymentView authOk = service.authorizePosPayment(
                new AuthorizePosPaymentCommand(
                        card.cardId(),
                        "M-ELECTRO",
                        "T-001",
                        "5732",
                        PosRail.TR_QR,
                        "00020101021226320012TR.COM.BKM520457325802TR",
                        20_000L,
                        "TRY"),
                "idem-pos-auth-2002", TRACE, MANDATE).value();
        assertThat(authOk.status()).isEqualTo(PosTransactionStatus.AUTHORIZED);

        // Acquirer capture fails -> compensates card hold, persists event & failure receipt before throwing
        failAcquirerCapture.set(true);
        assertThatThrownBy(() -> service.capturePosPayment(
                authOk.txId(),
                new CapturePosPaymentCommand(20_000L, "STL-FAIL-2002"),
                "idem-pos-cap-fail-01", TRACE, MANDATE))
                .isInstanceOf(PosSettlementCompensatedException.class);

        long compEvents = outbox.stream()
                .filter(m -> "evt.card.pos-settlement-compensated.v1".equals(m.ceType()))
                .count();
        assertThat(compEvents).isEqualTo(1L);
        assertThat(walletService.getWallet(wallet.walletId()).balanceMinorUnits()).isEqualTo(50_000L);

        // Retrying same Idempotency-Key replays failure without emitting duplicate compensation events
        assertThatThrownBy(() -> service.capturePosPayment(
                authOk.txId(),
                new CapturePosPaymentCommand(20_000L, "STL-FAIL-2002"),
                "idem-pos-cap-fail-01", TRACE, MANDATE))
                .isInstanceOf(PosSettlementCompensatedException.class);
        long compEventsAfterRetry = outbox.stream()
                .filter(m -> "evt.card.pos-settlement-compensated.v1".equals(m.ceType()))
                .count();
        assertThat(compEventsAfterRetry).isEqualTo(1L);

        // Freeze blocks subsequent POS authorizations
        VirtualCardView frozen = service.freezeVirtualCard(
                card.cardId(), new FreezeVirtualCardCommand("User requested lock"),
                "idem-vcard-freeze-01", TRACE, MANDATE).value();
        assertThat(frozen.status()).isEqualTo(VirtualCardStatus.FROZEN);
        assertThatThrownBy(() -> service.authorizePosPayment(
                new AuthorizePosPaymentCommand(
                        card.cardId(), "M-ELECTRO", "T-001", "5732", PosRail.EMV_CARD, null, 5_000L, "TRY"),
                "idem-pos-auth-frozen", TRACE, MANDATE))
                .isInstanceOf(IllegalStateException.class);
    }

    private static final class MutableClock extends Clock {
        private Instant current;

        private MutableClock(Instant initial) {
            this.current = initial;
        }

        void advance(Duration delta) {
            this.current = this.current.plus(delta);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }

    private static final class InMemoryWalletRepo implements WalletRepository {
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
    }

    private static final class InMemoryCardRepo implements com.bank.loan.domain.cardqr.VirtualCardRepository {
        private final Map<String, com.bank.loan.domain.cardqr.VirtualCard> store = new ConcurrentHashMap<>();

        @Override
        public com.bank.loan.domain.cardqr.VirtualCard save(com.bank.loan.domain.cardqr.VirtualCard card) {
            store.put(card.getCardId(), card);
            return card;
        }

        @Override
        public Optional<com.bank.loan.domain.cardqr.VirtualCard> findById(String cardId) {
            return Optional.ofNullable(store.get(cardId));
        }
    }

    private static final class InMemoryPosTxRepo implements com.bank.loan.domain.cardqr.PosTransactionRepository {
        private final Map<String, com.bank.loan.domain.cardqr.PosTransaction> store = new ConcurrentHashMap<>();

        @Override
        public com.bank.loan.domain.cardqr.PosTransaction save(com.bank.loan.domain.cardqr.PosTransaction tx) {
            store.put(tx.getTxId(), tx);
            return tx;
        }

        @Override
        public Optional<com.bank.loan.domain.cardqr.PosTransaction> findById(String txId) {
            return Optional.ofNullable(store.get(txId));
        }
    }

    private static final class InMemoryCashbackRepo implements com.bank.loan.domain.cardqr.CashbackRewardRepository {
        private final Map<String, com.bank.loan.domain.cardqr.CashbackGrant> store = new ConcurrentHashMap<>();

        @Override
        public com.bank.loan.domain.cardqr.CashbackGrant save(com.bank.loan.domain.cardqr.CashbackGrant grant) {
            store.put(grant.walletId() + "|" + grant.purchaseOrderId(), grant);
            return grant;
        }

        @Override
        public Optional<com.bank.loan.domain.cardqr.CashbackGrant> findByWalletAndOrder(
                String walletId, String purchaseOrderId) {
            return Optional.ofNullable(store.get(walletId + "|" + purchaseOrderId));
        }
    }

    private static final class SimpleIdemPort implements WalletIdempotencyPort {
        private final Map<String, Object> cache = new ConcurrentHashMap<>();

        @Override
        public <T> Optional<T> findReplay(String key, String requestHash, Class<T> responseType) {
            return Optional.ofNullable(responseType.cast(cache.get(key)));
        }

        @Override
        public void save(String key, String requestHash, Object response) {
            cache.putIfAbsent(key, response);
        }

        @Override
        public String hashPayload(String canonicalPayload) {
            return Integer.toHexString(canonicalPayload.hashCode());
        }
    }
}
