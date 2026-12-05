package com.bank.loan.domain.mandate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigInteger;
import java.time.Instant;
import java.util.Currency;
import java.util.Set;
import org.junit.jupiter.api.Test;

class LendAgentMandateDomainTest {

    private static final Instant NOW = Instant.parse("2026-12-05T10:00:00Z");
    private static final Currency TRY = Currency.getInstance("TRY");

    @Test
    void enforcesPerTxDailyMonthlyCapsCounterpartyAllowListExpiryAndRevocation() {
        LendAgentMandate mandate = LendAgentMandate.issue(
                "mandate-lend-01",
                "agent-shopper-1",
                "cust-001",
                TRY,
                BigInteger.valueOf(50_000L),
                BigInteger.valueOf(80_000L),
                BigInteger.valueOf(120_000L),
                BigInteger.valueOf(40_000L),
                300L,
                Set.of("merchant-hepsi-1"),
                Set.of(LendToolOperation.WALLET_TRANSFER, LendToolOperation.LOAN_OFFER_ACCEPT_HITL),
                NOW.plusSeconds(3600),
                NOW);

        // Allowed within caps
        mandate.checkExecutionAllowed(
                LendToolOperation.WALLET_TRANSFER,
                "merchant-hepsi-1",
                BigInteger.valueOf(45_000L),
                TRY,
                NOW);
        mandate.recordSpend(BigInteger.valueOf(45_000L), NOW);

        // Exceeds per-tx cap
        assertThatThrownBy(() -> mandate.checkExecutionAllowed(
                LendToolOperation.WALLET_TRANSFER,
                "merchant-hepsi-1",
                BigInteger.valueOf(55_000L),
                TRY,
                NOW))
                .isInstanceOf(MandatePolicyViolationException.class)
                .extracting("denialCode")
                .isEqualTo("MANDATE_PER_TX_CAP_EXCEEDED");

        // Exceeds daily cap (45_000 + 40_000 > 80_000)
        assertThatThrownBy(() -> mandate.checkExecutionAllowed(
                LendToolOperation.WALLET_TRANSFER,
                "merchant-hepsi-1",
                BigInteger.valueOf(40_000L),
                TRY,
                NOW))
                .isInstanceOf(MandatePolicyViolationException.class)
                .extracting("denialCode")
                .isEqualTo("MANDATE_DAILY_CAP_EXCEEDED");

        // Next day resets daily counter, but monthly cumulative spend still tracks 45_000
        Instant nextDay = NOW.plusSeconds(86400);
        LendAgentMandate longerMandate = LendAgentMandate.issue(
                "mandate-lend-02",
                "agent-shopper-1",
                "cust-001",
                TRY,
                BigInteger.valueOf(50_000L),
                BigInteger.valueOf(80_000L),
                BigInteger.valueOf(100_000L),
                BigInteger.valueOf(40_000L),
                300L,
                Set.of("merchant-hepsi-1"),
                Set.of(LendToolOperation.WALLET_TRANSFER),
                NOW.plusSeconds(40L * 86400L),
                NOW);
        longerMandate.recordSpend(BigInteger.valueOf(45_000L), NOW);
        longerMandate.recordSpend(BigInteger.valueOf(45_000L), nextDay);
        assertThat(longerMandate.getMonthlySpentMinorUnits()).isEqualTo(BigInteger.valueOf(90_000L));

        Instant dayThree = nextDay.plusSeconds(86400);
        assertThatThrownBy(() -> longerMandate.checkExecutionAllowed(
                LendToolOperation.WALLET_TRANSFER,
                "merchant-hepsi-1",
                BigInteger.valueOf(20_000L),
                TRY,
                dayThree))
                .isInstanceOf(MandatePolicyViolationException.class)
                .extracting("denialCode")
                .isEqualTo("MANDATE_MONTHLY_CAP_EXCEEDED");

        // Next month resets monthly counter cleanly
        Instant nextMonth = NOW.plusSeconds(32L * 86400L);
        longerMandate.checkExecutionAllowed(
                LendToolOperation.WALLET_TRANSFER,
                "merchant-hepsi-1",
                BigInteger.valueOf(20_000L),
                TRY,
                nextMonth);

        // Counterparty, operation, currency, expiry, revocation checks
        assertThatThrownBy(() -> mandate.checkExecutionAllowed(
                LendToolOperation.WALLET_TRANSFER,
                "unknown-merchant",
                BigInteger.valueOf(1_000L),
                TRY,
                NOW))
                .isInstanceOf(MandatePolicyViolationException.class)
                .extracting("denialCode")
                .isEqualTo("MANDATE_COUNTERPARTY_DENIED");

        assertThatThrownBy(() -> mandate.checkExecutionAllowed(
                LendToolOperation.LOAN_UNDERWRITING_EVALUATE,
                "merchant-hepsi-1",
                BigInteger.valueOf(1_000L),
                TRY,
                NOW))
                .isInstanceOf(MandatePolicyViolationException.class)
                .extracting("denialCode")
                .isEqualTo("MANDATE_OPERATION_DENIED");

        assertThatThrownBy(() -> mandate.checkExecutionAllowed(
                LendToolOperation.WALLET_TRANSFER,
                "merchant-hepsi-1",
                BigInteger.valueOf(1_000L),
                Currency.getInstance("USD"),
                NOW))
                .isInstanceOf(MandatePolicyViolationException.class)
                .extracting("denialCode")
                .isEqualTo("MANDATE_CURRENCY_MISMATCH");

        assertThatThrownBy(() -> mandate.checkExecutionAllowed(
                LendToolOperation.WALLET_TRANSFER,
                "merchant-hepsi-1",
                BigInteger.valueOf(1_000L),
                TRY,
                NOW.plusSeconds(4000)))
                .isInstanceOf(MandatePolicyViolationException.class)
                .extracting("denialCode")
                .isEqualTo("MANDATE_EXPIRED");

        mandate.revoke("Customer revoked via app", NOW.plusSeconds(10));
        assertThat(mandate.isRevoked()).isTrue();
        assertThatThrownBy(() -> mandate.checkExecutionAllowed(
                LendToolOperation.WALLET_TRANSFER,
                "merchant-hepsi-1",
                BigInteger.valueOf(1_000L),
                TRY,
                NOW.plusSeconds(20)))
                .isInstanceOf(MandatePolicyViolationException.class)
                .extracting("denialCode")
                .isEqualTo("MANDATE_REVOKED");
    }

    @Test
    void enforcesHitlApprovalBindingAndDefaultDenyTimeout() {
        HitlApprovalRequest pending = HitlApprovalRequest.pending(
                "mandate-hitl-1",
                LendToolOperation.LOAN_OFFER_ACCEPT_HITL,
                "bank-partner-1",
                BigInteger.valueOf(250_000L),
                "TRY",
                NOW,
                120L);

        assertThatThrownBy(() -> pending.assertUsableFor(
                "mandate-hitl-1",
                LendToolOperation.LOAN_OFFER_ACCEPT_HITL,
                "bank-partner-1",
                BigInteger.valueOf(250_000L),
                "TRY",
                NOW.plusSeconds(10)))
                .isInstanceOf(HitlApprovalRequiredException.class);

        HitlApprovalRequest expired = pending.expireIfTimedOut(NOW.plusSeconds(121));
        assertThat(expired.status()).isEqualTo(HitlStatus.EXPIRED);
        assertThatThrownBy(() -> expired.assertUsableFor(
                "mandate-hitl-1",
                LendToolOperation.LOAN_OFFER_ACCEPT_HITL,
                "bank-partner-1",
                BigInteger.valueOf(250_000L),
                "TRY",
                NOW.plusSeconds(122)))
                .isInstanceOf(MandatePolicyViolationException.class)
                .extracting("denialCode")
                .isEqualTo("HITL_APPROVAL_EXPIRED");

        HitlApprovalRequest approved = pending.decide(true, "cust-1", "Accepted APR", NOW.plusSeconds(30));
        approved.assertUsableFor(
                "mandate-hitl-1",
                LendToolOperation.LOAN_OFFER_ACCEPT_HITL,
                "bank-partner-1",
                BigInteger.valueOf(250_000L),
                "TRY",
                NOW.plusSeconds(35));

        assertThatThrownBy(() -> approved.assertUsableFor(
                "mandate-hitl-1",
                LendToolOperation.LOAN_OFFER_ACCEPT_HITL,
                "bank-partner-1",
                BigInteger.valueOf(999_999L),
                "TRY",
                NOW.plusSeconds(35)))
                .isInstanceOf(MandatePolicyViolationException.class)
                .extracting("denialCode")
                .isEqualTo("HITL_BINDING_MISMATCH");

        HitlApprovalRequest rejected = pending.decide(false, "cust-1", "Too expensive", NOW.plusSeconds(30));
        assertThatThrownBy(() -> rejected.assertUsableFor(
                "mandate-hitl-1",
                LendToolOperation.LOAN_OFFER_ACCEPT_HITL,
                "bank-partner-1",
                BigInteger.valueOf(250_000L),
                "TRY",
                NOW.plusSeconds(35)))
                .isInstanceOf(MandatePolicyViolationException.class)
                .extracting("denialCode")
                .isEqualTo("HITL_APPROVAL_REJECTED");

        // Approved HITL transitions cleanly to single-use CONSUMED and rejects replay or re-decision
        HitlApprovalRequest consumed = approved.markConsumed(NOW.plusSeconds(36));
        assertThat(consumed.status()).isEqualTo(HitlStatus.CONSUMED);
        assertThatThrownBy(() -> consumed.assertUsableFor(
                "mandate-hitl-1",
                LendToolOperation.LOAN_OFFER_ACCEPT_HITL,
                "bank-partner-1",
                BigInteger.valueOf(250_000L),
                "TRY",
                NOW.plusSeconds(37)))
                .isInstanceOf(MandatePolicyViolationException.class)
                .extracting("denialCode")
                .isEqualTo("HITL_ALREADY_CONSUMED");
        assertThatThrownBy(() -> consumed.markConsumed(NOW.plusSeconds(38)))
                .isInstanceOf(MandatePolicyViolationException.class)
                .extracting("denialCode")
                .isEqualTo("HITL_ALREADY_CONSUMED");
        assertThatThrownBy(() -> consumed.decide(true, "cust-1", "replay", NOW.plusSeconds(38)))
                .isInstanceOf(MandatePolicyViolationException.class)
                .extracting("denialCode")
                .isEqualTo("HITL_ALREADY_CONSUMED");
        assertThatThrownBy(() -> rejected.markConsumed(NOW.plusSeconds(38)))
                .isInstanceOf(MandatePolicyViolationException.class)
                .extracting("denialCode")
                .isEqualTo("HITL_APPROVAL_REJECTED");
        assertThatThrownBy(() -> expired.markConsumed(NOW.plusSeconds(125)))
                .isInstanceOf(MandatePolicyViolationException.class)
                .extracting("denialCode")
                .isEqualTo("HITL_APPROVAL_EXPIRED");
        assertThatThrownBy(() -> pending.markConsumed(NOW.plusSeconds(10)))
                .isInstanceOf(HitlApprovalRequiredException.class);
        assertThatThrownBy(() -> approved.decide(false, "cust-1", "late change", NOW.plusSeconds(40)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> pending.decide(true, "cust-1", "timed out", NOW.plusSeconds(121)))
                .isInstanceOf(MandatePolicyViolationException.class)
                .extracting("denialCode")
                .isEqualTo("HITL_APPROVAL_EXPIRED");
        assertThat(approved.expireIfTimedOut(NOW.plusSeconds(500)).status()).isEqualTo(HitlStatus.APPROVED);
    }

    @Test
    void enforcesPositiveCapsZeroAmountGuardAndMandateMetadataAccessors() {
        assertThatThrownBy(() -> LendAgentMandate.issue(
                "m-zero-cap",
                "agent-1",
                "cust-1",
                TRY,
                BigInteger.ZERO,
                BigInteger.TEN,
                BigInteger.TEN,
                BigInteger.ZERO,
                60L,
                Set.of("m1"),
                Set.of(LendToolOperation.WALLET_TRANSFER),
                NOW.plusSeconds(600),
                NOW))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> LendAgentMandate.issue(
                "m-bad-timeout",
                "agent-1",
                "cust-1",
                TRY,
                BigInteger.TEN,
                BigInteger.TEN,
                BigInteger.TEN,
                BigInteger.ZERO,
                5L,
                Set.of("m1"),
                Set.of(LendToolOperation.WALLET_TRANSFER),
                NOW.plusSeconds(600),
                NOW))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> LendAgentMandate.issue(
                " ",
                "agent-1",
                "cust-1",
                TRY,
                BigInteger.TEN,
                BigInteger.TEN,
                BigInteger.TEN,
                BigInteger.ZERO,
                60L,
                Set.of("m1"),
                Set.of(LendToolOperation.WALLET_TRANSFER),
                NOW.plusSeconds(600),
                NOW))
                .isInstanceOf(IllegalArgumentException.class);

        LendAgentMandate m = LendAgentMandate.issue(
                "m-meta-1",
                "agent-meta",
                "cust-meta",
                TRY,
                BigInteger.valueOf(100),
                BigInteger.valueOf(200),
                BigInteger.valueOf(300),
                BigInteger.valueOf(50),
                60L,
                Set.of("m1"),
                Set.of(LendToolOperation.WALLET_TRANSFER),
                NOW.plusSeconds(600),
                NOW);
        assertThat(m.getAgentId()).isEqualTo("agent-meta");
        assertThat(m.getCustomerRef()).isEqualTo("cust-meta");
        assertThat(m.getPerTxCapMinorUnits()).isEqualTo(BigInteger.valueOf(100));
        assertThat(m.getDailyCapMinorUnits()).isEqualTo(BigInteger.valueOf(200));
        assertThat(m.getMonthlyCapMinorUnits()).isEqualTo(BigInteger.valueOf(300));
        assertThat(m.getHitlApprovalThresholdMinorUnits()).isEqualTo(BigInteger.valueOf(50));
        assertThat(m.getHitlTimeoutSeconds()).isEqualTo(60L);
        assertThat(m.getAllowedCounterparties()).containsExactly("m1");
        assertThat(m.getAllowedOperations()).containsExactly(LendToolOperation.WALLET_TRANSFER);
        assertThat(m.getExpiresAt()).isEqualTo(NOW.plusSeconds(600));
        assertThat(m.getDailySpentMinorUnits()).isEqualTo(BigInteger.ZERO);
        assertThat(m.getVersion()).isEqualTo(1L);

        assertThatThrownBy(() -> m.checkExecutionAllowed(
                LendToolOperation.WALLET_TRANSFER, "m1", BigInteger.ZERO, TRY, NOW))
                .isInstanceOf(IllegalArgumentException.class);

        m.revoke("First revoke", NOW.plusSeconds(5));
        long revVersion = m.getVersion();
        m.revoke("Idempotent second revoke", NOW.plusSeconds(6));
        assertThat(m.getVersion()).isEqualTo(revVersion);
        assertThat(m.getRevokedAt()).isEqualTo(NOW.plusSeconds(5));
        assertThat(m.getRevocationReason()).isEqualTo("First revoke");
    }
}
