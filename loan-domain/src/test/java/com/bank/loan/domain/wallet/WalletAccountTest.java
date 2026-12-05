package com.bank.loan.domain.wallet;

import com.bank.shared.kernel.domain.CustomerId;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Currency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WalletAccountTest {

    private static final Currency TRY = Currency.getInstance("TRY");
    private static final Instant NOW = Instant.parse("2026-12-05T06:00:00Z");

    @Test
    void opensActiveWalletWithVerifiedKycAndEmitsOpenedEvent() {
        WalletAccount wallet = WalletAccount.open(
                WalletId.of("WAL-001"),
                CustomerId.of("CUST-TR-001"),
                KycLevel.VERIFIED,
                TRY,
                NOW);

        assertThat(wallet.getId().getValue()).isEqualTo("WAL-001");
        assertThat(wallet.getStatus()).isEqualTo(WalletStatus.ACTIVE);
        assertThat(wallet.getBalanceMinorUnits()).isZero();
        assertThat(wallet.getCurrency()).isEqualTo(TRY);
        assertThat(wallet.getEntries()).isEmpty();
        assertThat(wallet.getDomainEvents())
                .hasSize(1)
                .first()
                .isInstanceOf(WalletEvents.WalletOpenedEvent.class)
                .extracting(e -> ((WalletEvents.WalletOpenedEvent) e).getEventType())
                .isEqualTo("evt.acc.account.v1");
    }

    @Test
    void rejectsWalletOpeningWithoutVerifiedKyc() {
        assertThatThrownBy(() -> WalletAccount.open(
                WalletId.of("WAL-002"),
                CustomerId.of("CUST-TR-002"),
                KycLevel.BASIC,
                TRY,
                NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("VERIFIED KYC");
    }

    @Test
    void topsUpViaInFamilyCardAndBankTransferRailsAndAppendsImmutableEntries() {
        WalletAccount wallet = WalletAccount.open(
                WalletId.of("WAL-003"),
                CustomerId.of("CUST-TR-003"),
                KycLevel.VERIFIED,
                TRY,
                NOW);
        wallet.clearDomainEvents();

        WalletLedgerEntry cardEntry = wallet.topUp(
                50_000L, TRY, TopUpRail.CARD, "card-ref-101", NOW.plusSeconds(10));
        WalletLedgerEntry transferEntry = wallet.topUp(
                25_000L, TRY, TopUpRail.BANK_TRANSFER, "eft-ref-202", NOW.plusSeconds(20));

        assertThat(wallet.getBalanceMinorUnits()).isEqualTo(75_000L);
        assertThat(wallet.getEntries()).hasSize(2);
        assertThat(cardEntry.entryType()).isEqualTo(WalletLedgerEntry.EntryType.CREDIT_TOP_UP);
        assertThat(cardEntry.balanceAfterMinorUnits()).isEqualTo(50_000L);
        assertThat(transferEntry.rail()).isEqualTo(TopUpRail.BANK_TRANSFER.name());
        assertThat(transferEntry.balanceAfterMinorUnits()).isEqualTo(75_000L);
        assertThat(wallet.getDomainEvents()).hasSize(2)
                .allSatisfy(ev -> assertThat(ev.getEventType()).isEqualTo("evt.wallet.topped-up.v1"));
    }

    @Test
    void paysAtCheckoutWithSplitTenderWalletFirstThenCardThenShoppingCredit() {
        WalletAccount wallet = WalletAccount.open(
                WalletId.of("WAL-004"),
                CustomerId.of("CUST-TR-004"),
                KycLevel.VERIFIED,
                TRY,
                NOW);
        wallet.topUp(30_000L, TRY, TopUpRail.CARD, "card-ref-1", NOW.plusSeconds(5));
        wallet.clearDomainEvents();

        SplitTenderAllocation split = wallet.payWithSplitTender(
                "ORD-9001",
                100_000L,
                TRY,
                40_000L,
                50_000L,
                NOW.plusSeconds(30));

        assertThat(split.walletDebitedMinorUnits()).isEqualTo(30_000L);
        assertThat(split.cardFallbackMinorUnits()).isEqualTo(40_000L);
        assertThat(split.shoppingCreditMinorUnits()).isEqualTo(30_000L);
        assertThat(split.totalMinorUnits()).isEqualTo(100_000L);
        assertThat(wallet.getBalanceMinorUnits()).isZero();
        assertThat(wallet.getEntries()).hasSize(2);
        assertThat(wallet.getDomainEvents())
                .hasSize(1)
                .first()
                .isInstanceOf(WalletEvents.WalletDebitedEvent.class);
    }

    @Test
    void failsFastWhenSplitTenderCannotCoverOrderTotal() {
        WalletAccount wallet = WalletAccount.open(
                WalletId.of("WAL-005"),
                CustomerId.of("CUST-TR-005"),
                KycLevel.VERIFIED,
                TRY,
                NOW);
        wallet.topUp(10_000L, TRY, TopUpRail.BANK_TRANSFER, "eft-1", NOW.plusSeconds(5));

        assertThatThrownBy(() -> wallet.payWithSplitTender(
                "ORD-9002",
                50_000L,
                TRY,
                10_000L,
                10_000L,
                NOW.plusSeconds(15)))
                .isInstanceOf(InsufficientWalletFundingException.class)
                .hasMessageContaining("ORD-9002");
        assertThat(wallet.getBalanceMinorUnits()).isEqualTo(10_000L);
    }

    @Test
    void creditsInstantRefundToWalletAndRejectsFrozenOrCurrencyMismatch() {
        WalletAccount wallet = WalletAccount.open(
                WalletId.of("WAL-006"),
                CustomerId.of("CUST-TR-006"),
                KycLevel.VERIFIED,
                TRY,
                NOW);
        wallet.topUp(20_000L, TRY, TopUpRail.CARD, "card-1", NOW.plusSeconds(5));
        wallet.payWithSplitTender("ORD-9003", 15_000L, TRY, 0L, 0L, NOW.plusSeconds(10));
        wallet.clearDomainEvents();

        WalletLedgerEntry refund = wallet.refundToWallet(
                "ORD-9003", 15_000L, TRY, "Customer return", NOW.plusSeconds(20));

        assertThat(wallet.getBalanceMinorUnits()).isEqualTo(20_000L);
        assertThat(refund.entryType()).isEqualTo(WalletLedgerEntry.EntryType.CREDIT_REFUND);
        assertThat(wallet.getDomainEvents())
                .hasSize(1)
                .first()
                .isInstanceOf(WalletEvents.WalletRefundedEvent.class);

        assertThatThrownBy(() -> wallet.topUp(1_000L, Currency.getInstance("EUR"), TopUpRail.CARD, "c2", NOW))
                .isInstanceOf(IllegalArgumentException.class);

        wallet.freeze();
        assertThatThrownBy(() -> wallet.refundToWallet("ORD-9003", 500L, TRY, "Late", NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ACTIVE");
    }

    @Test
    void enforcesValueObjectAndValidationInvariantsAndSupportsCreditFailedEvent() {
        WalletId a = WalletId.of("WAL-EQ-1");
        WalletId b = WalletId.of("WAL-EQ-1");
        assertThat(a).isEqualTo(b).hasSameHashCodeAs(b);
        assertThat(a.toString()).isEqualTo("WAL-EQ-1");
        assertThat(a).isNotEqualTo("WAL-EQ-1");
        assertThatThrownBy(() -> WalletId.of(" "))
                .isInstanceOf(IllegalArgumentException.class);

        WalletAccount wallet = WalletAccount.open(
                WalletId.generate(),
                CustomerId.of("CUST-TR-007"),
                KycLevel.VERIFIED,
                TRY,
                NOW);
        assertThat(wallet.getCustomerId().getValue()).isEqualTo("CUST-TR-007");
        assertThat(wallet.getKycLevel()).isEqualTo(KycLevel.VERIFIED);
        assertThat(wallet.getUpdatedAt()).isEqualTo(NOW);

        assertThatThrownBy(() -> wallet.topUp(0L, TRY, TopUpRail.CARD, "ref", NOW))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> wallet.topUp(100L, TRY, TopUpRail.CARD, " ", NOW))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> wallet.payWithSplitTender("ORD-X", 100L, TRY, -1L, 0L, NOW))
                .isInstanceOf(IllegalArgumentException.class);

        var failed = new WalletEvents.WalletCreditFailedEvent(
                "evt-fail-1", NOW, wallet.getId().getValue(), "ref-9", "RAIL_REJECTED");
        assertThat(failed.getEventId()).isEqualTo("evt-fail-1");
        assertThat(failed.getOccurredOn()).isEqualTo(NOW);
        assertThat(failed.getEventType()).isEqualTo("wallet.credit.failed.v1");
    }
}
