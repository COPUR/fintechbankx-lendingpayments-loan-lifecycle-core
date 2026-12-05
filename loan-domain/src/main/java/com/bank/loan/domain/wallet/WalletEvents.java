package com.bank.loan.domain.wallet;

import com.bank.shared.kernel.domain.DomainEvent;

import java.time.Instant;
import java.util.Currency;

public final class WalletEvents {

    private WalletEvents() {
    }

    public record WalletOpenedEvent(
            String eventId,
            Instant occurredOn,
            String walletId,
            String customerRef,
            KycLevel kycLevel,
            Currency currency
    ) implements DomainEvent {
        @Override
        public String getEventId() {
            return eventId;
        }

        @Override
        public Instant getOccurredOn() {
            return occurredOn;
        }

        @Override
        public String getEventType() {
            return "evt.acc.account.v1";
        }
    }

    public record WalletToppedUpEvent(
            String eventId,
            Instant occurredOn,
            String walletId,
            String transactionId,
            long amountMinorUnits,
            long balanceAfterMinorUnits,
            Currency currency,
            TopUpRail rail,
            String railReference
    ) implements DomainEvent {
        @Override
        public String getEventId() {
            return eventId;
        }

        @Override
        public Instant getOccurredOn() {
            return occurredOn;
        }

        @Override
        public String getEventType() {
            return "evt.wallet.topped-up.v1";
        }
    }

    public record WalletDebitedEvent(
            String eventId,
            Instant occurredOn,
            String walletId,
            String transactionId,
            SplitTenderAllocation allocation,
            long balanceAfterMinorUnits
    ) implements DomainEvent {
        @Override
        public String getEventId() {
            return eventId;
        }

        @Override
        public Instant getOccurredOn() {
            return occurredOn;
        }

        @Override
        public String getEventType() {
            return "evt.wallet.debited.v1";
        }
    }

    public record WalletRefundedEvent(
            String eventId,
            Instant occurredOn,
            String walletId,
            String transactionId,
            long amountMinorUnits,
            long balanceAfterMinorUnits,
            Currency currency,
            String originalOrderId,
            String reason
    ) implements DomainEvent {
        @Override
        public String getEventId() {
            return eventId;
        }

        @Override
        public Instant getOccurredOn() {
            return occurredOn;
        }

        @Override
        public String getEventType() {
            return "evt.wallet.refunded.v1";
        }
    }

    public record WalletCreditFailedEvent(
            String eventId,
            Instant occurredOn,
            String walletId,
            String referenceId,
            String reasonCode
    ) implements DomainEvent {
        @Override
        public String getEventId() {
            return eventId;
        }

        @Override
        public Instant getOccurredOn() {
            return occurredOn;
        }

        @Override
        public String getEventType() {
            return "wallet.credit.failed.v1";
        }
    }
}
