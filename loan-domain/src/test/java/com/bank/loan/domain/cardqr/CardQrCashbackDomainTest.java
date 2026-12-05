package com.bank.loan.domain.cardqr;

import com.bank.loan.domain.wallet.InsufficientWalletFundingException;
import com.bank.loan.domain.wallet.KycLevel;
import com.bank.loan.domain.wallet.WalletAccount;
import com.bank.loan.domain.wallet.WalletId;
import com.bank.loan.domain.wallet.WalletLedgerEntry;
import com.bank.shared.kernel.domain.CustomerId;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Currency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CardQrCashbackDomainTest {

    private static final Instant NOW = Instant.parse("2026-12-05T08:00:00Z");
    private static final Currency TRY_CCY = Currency.getInstance("TRY");

    @Test
    void cashbackCampaignPolicyComputesCappedRewardsAndWalletClawbackInvariants() {
        CashbackCampaignPolicy policy = CashbackCampaignPolicy.defaultRules();
        CashbackCampaignPolicy.CashbackCalculation evCalc =
                policy.calculate(CashbackCategory.EV_MARKETPLACE, 200_000L);
        assertThat(evCalc.rateBps()).isEqualTo(500);
        assertThat(evCalc.rewardMinorUnits()).isEqualTo(10_000L);

        CashbackCampaignPolicy.CashbackCalculation capped =
                policy.calculate(CashbackCategory.EV_MARKETPLACE, 5_000_000L);
        assertThat(capped.rewardMinorUnits()).isEqualTo(50_000L);

        WalletAccount wallet = WalletAccount.open(
                WalletId.generate(), CustomerId.of("CUST-CB-1"), KycLevel.VERIFIED, TRY_CCY, NOW);
        WalletLedgerEntry earned = wallet.creditCashback(
                "CAMP-EV-2026", "ORD-CB-1", 10_000L, TRY_CCY, NOW.plusSeconds(5));
        assertThat(earned.entryType()).isEqualTo(WalletLedgerEntry.EntryType.CREDIT_CASHBACK);
        assertThat(wallet.getBalanceMinorUnits()).isEqualTo(10_000L);

        WalletLedgerEntry clawed = wallet.clawbackCashback(
                "CAMP-EV-2026", "ORD-CB-1", 4_000L, TRY_CCY, "Partial item return", NOW.plusSeconds(10));
        assertThat(clawed.entryType()).isEqualTo(WalletLedgerEntry.EntryType.DEBIT_CASHBACK_CLAWBACK);
        assertThat(wallet.getBalanceMinorUnits()).isEqualTo(6_000L);

        assertThatThrownBy(() -> wallet.clawbackCashback(
                "CAMP-EV-2026", "ORD-CB-1", 7_000L, TRY_CCY, "Over balance", NOW.plusSeconds(15)))
                .isInstanceOf(IllegalStateException.class);

        // BigInteger intermediate math prevents Long.MAX_VALUE multiplication overflow while preserving cap
        CashbackCampaignPolicy.CashbackCalculation hugePurchase =
                policy.calculate(CashbackCategory.EV_MARKETPLACE, Long.MAX_VALUE);
        assertThat(hugePurchase.rewardMinorUnits()).isEqualTo(50_000L);

        // Post-spend cashback shortfall records receivable without negative balance and offsets future top-ups
        wallet.debitForPosSettlement("TX-SPEND-ALL", 6_000L, TRY_CCY, "MERCH-1", "EMV_CARD", NOW.plusSeconds(20));
        assertThat(wallet.getBalanceMinorUnits()).isZero();
        WalletAccount.CashbackClawbackResult shortfall = wallet.clawbackCashbackWithShortfall(
                "CAMP-EV-2026", "ORD-CB-1", 4_000L, TRY_CCY, "Post-spend return", NOW.plusSeconds(25));
        assertThat(shortfall.debitedMinorUnits()).isZero();
        assertThat(shortfall.shortfallReceivableMinorUnits()).isEqualTo(4_000L);
        assertThat(wallet.getBalanceMinorUnits()).isZero();
        assertThat(wallet.getCashbackClawbackReceivableMinorUnits()).isEqualTo(4_000L);

        wallet.topUp(10_000L, TRY_CCY, com.bank.loan.domain.wallet.TopUpRail.CARD, "topup-offset", NOW.plusSeconds(30));
        assertThat(wallet.getBalanceMinorUnits()).isEqualTo(6_000L);
        assertThat(wallet.getCashbackClawbackReceivableMinorUnits()).isZero();
    }

    @Test
    void virtualCardEnforcesTokenizedPanLimitsFreezeAndDailyReset() {
        WalletAccount wallet = WalletAccount.open(
                WalletId.generate(), CustomerId.of("CUST-VC-1"), KycLevel.VERIFIED, TRY_CCY, NOW);
        VirtualCard card = VirtualCard.issue(
                wallet.getId().getValue(),
                wallet.getCustomerId().getValue(),
                "Shopper Virtual 01",
                TRY_CCY,
                50_000L,
                80_000L,
                NOW);

        assertThat(card.getTokenizedPanHash()).matches("^[0-9a-f]{64}$");
        assertThat(card.getMaskedPan()).matches("^5400\\*{8}[0-9]{4}$");
        assertThat(card.getStatus()).isEqualTo(VirtualCardStatus.ACTIVE);

        card.authorizePosSpend(45_000L, TRY_CCY, NOW.plusSeconds(60));
        assertThat(card.getDailySpentMinorUnits()).isEqualTo(45_000L);

        assertThatThrownBy(() -> card.authorizePosSpend(55_000L, TRY_CCY, NOW.plusSeconds(120)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("per-tx");
        assertThatThrownBy(() -> card.authorizePosSpend(40_000L, TRY_CCY, NOW.plusSeconds(120)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("daily");

        // Next UTC day resets daily spent cap cleanly
        Instant nextDay = Instant.parse("2026-12-06T01:00:00Z");
        card.authorizePosSpend(40_000L, TRY_CCY, nextDay);
        assertThat(card.getDailySpentMinorUnits()).isEqualTo(40_000L);

        // Releasing a stale Day-1 hold on Day-2 must NOT corrupt Day-2's spent total
        card.releaseDailyHold(25_000L, NOW.plusSeconds(60), nextDay.plusSeconds(30));
        assertThat(card.getDailySpentMinorUnits()).isEqualTo(40_000L);

        // Releasing a same-day (Day-2) hold decrements Day-2's spent total cleanly
        card.releaseDailyHold(10_000L, nextDay, nextDay.plusSeconds(40));
        assertThat(card.getDailySpentMinorUnits()).isEqualTo(30_000L);

        card.freeze("Suspicious terminal probe", Instant.parse("2026-12-06T01:05:00Z"));
        assertThat(card.getStatus()).isEqualTo(VirtualCardStatus.FROZEN);
        assertThat(card.getEmvTokenStatus()).isEqualTo(EmvTokenStatus.SUSPENDED);
        assertThatThrownBy(() -> card.authorizePosSpend(5_000L, TRY_CCY, Instant.parse("2026-12-06T01:06:00Z")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void posTransactionValidatesTrQrPayloadCaptureBoundsAndWalletDebitRollback() {
        WalletAccount wallet = WalletAccount.open(
                WalletId.generate(), CustomerId.of("CUST-POS-1"), KycLevel.VERIFIED, TRY_CCY, NOW);
        wallet.topUp(30_000L, TRY_CCY, com.bank.loan.domain.wallet.TopUpRail.CARD, "ref-1", NOW);

        String trQrBase = "00020101021226140012TR.COM.BKM520454115802TR6304";
        String validTrQr = trQrBase + PosTransaction.computeEmvCrc16(trQrBase);
        PosTransaction trQr = PosTransaction.authorize(
                "CRD-1",
                wallet.getId().getValue(),
                "MERCH-TR-01",
                "TERM-POS-01",
                "5411",
                PosRail.TR_QR,
                validTrQr,
                25_000L,
                TRY_CCY,
                NOW);
        assertThat(trQr.getStatus()).isEqualTo(PosTransactionStatus.AUTHORIZED);

        // Corrupted Tag 63 CRC, truncated TLV, and TR.COM.BKM outside tags 26..51 are rejected
        String badCrcQr = trQrBase + "0000";
        assertThatThrownBy(() -> PosTransaction.authorize(
                "CRD-1",
                wallet.getId().getValue(),
                "MERCH-TR-01",
                "TERM-POS-01",
                "5411",
                PosRail.TR_QR,
                badCrcQr,
                10_000L,
                TRY_CCY,
                NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("CRC");
        assertThatThrownBy(() -> PosTransaction.authorize(
                "CRD-1",
                wallet.getId().getValue(),
                "MERCH-TR-01",
                "TERM-POS-01",
                "5411",
                PosRail.TR_QR,
                "0002015210TR.COM.BKM",
                10_000L,
                TRY_CCY,
                NOW))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PosTransaction.authorize(
                "CRD-1",
                wallet.getId().getValue(),
                "MERCH-TR-01",
                "TERM-POS-01",
                "5411",
                PosRail.TR_QR,
                "INVALID-QR",
                10_000L,
                TRY_CCY,
                NOW))
                .isInstanceOf(IllegalArgumentException.class);

        // Authorization hold protects held funds against concurrent split-tender or second hold
        wallet.placePosAuthorizationHold(trQr.getTxId(), 25_000L, TRY_CCY, NOW);
        assertThat(wallet.availableBalanceMinorUnits()).isEqualTo(5_000L);
        assertThatThrownBy(() -> wallet.placePosAuthorizationHold("TX-HOLD-2", 6_000L, TRY_CCY, NOW.plusSeconds(1)))
                .isInstanceOf(InsufficientWalletFundingException.class);

        assertThatThrownBy(() -> trQr.capture(26_000L, "STL-OVER", NOW.plusSeconds(10)))
                .isInstanceOf(IllegalStateException.class);

        trQr.capture(25_000L, "STL-OK", NOW.plusSeconds(10));
        assertThat(trQr.getStatus()).isEqualTo(PosTransactionStatus.CAPTURED);
        wallet.debitForPosSettlement(
                trQr.getTxId(), 25_000L, 25_000L, TRY_CCY, "MERCH-TR-01", "TR_QR", NOW.plusSeconds(10));
        assertThat(wallet.getHeldBalanceMinorUnits()).isZero();
        assertThat(wallet.getBalanceMinorUnits()).isEqualTo(5_000L);

        assertThatThrownBy(() -> wallet.debitForPosSettlement(
                "TX-FAIL", 10_000L, TRY_CCY, "MERCH-TR-01", "TR_QR", NOW.plusSeconds(20)))
                .isInstanceOf(InsufficientWalletFundingException.class);

        wallet.creditPosRollbackCompensation(
                trQr.getTxId(), 25_000L, TRY_CCY, "Acquirer settlement failed", NOW.plusSeconds(30));
        assertThat(wallet.getBalanceMinorUnits()).isEqualTo(30_000L);
    }
}
