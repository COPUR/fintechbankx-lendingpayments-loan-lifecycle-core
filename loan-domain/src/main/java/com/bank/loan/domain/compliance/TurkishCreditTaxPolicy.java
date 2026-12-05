package com.bank.loan.domain.compliance;

import java.util.List;
import java.util.Objects;

public record TurkishCreditTaxPolicy(
        int bsmvBps,
        int kkdfBps,
        boolean kkdfAppliesToOriginationFee,
        String statutoryReference,
        List<String> counselVerificationItems
) {

    public TurkishCreditTaxPolicy {
        if (bsmvBps < 0 || bsmvBps > 10_000) {
            throw new IllegalArgumentException("bsmvBps must be between 0 and 10000");
        }
        if (kkdfBps < 0 || kkdfBps > 10_000) {
            throw new IllegalArgumentException("kkdfBps must be between 0 and 10000");
        }
        Objects.requireNonNull(statutoryReference, "statutoryReference must not be null");
        if (statutoryReference.isBlank()) {
            throw new IllegalArgumentException("statutoryReference must not be blank");
        }
        counselVerificationItems = counselVerificationItems == null
                ? List.of()
                : List.copyOf(counselVerificationItems);
    }

    public static TurkishCreditTaxPolicy forPurpose(LoanPurposeCategory purpose) {
        Objects.requireNonNull(purpose, "loanPurpose must not be null");
        List<String> counselItems = List.of(
                "Confirm BSMV rate (Gider Vergileri Kanunu No. 6802 Art. 33 / Presidential Decision 7345) per product sub-code",
                "Confirm KKDF rate (Decree 88/12944 / 2010/974) applicability for shopping-credit/BNPL vs cash consumer credit",
                "Confirm whether origination/file allocation fees are exempt from KKDF under current GIB circulars",
                "Confirm early-payoff partial BSMV/KKDF refund rounding policy under Law No. 6502 Art. 27"
        );
        return switch (purpose) {
            case CONSUMER_CASH, SHOPPING_CREDIT -> new TurkishCreditTaxPolicy(
                    1500,
                    1500,
                    false,
                    "Law No. 6502 Art. 23-24; Law No. 6802 Art. 33 (BSMV 15%); Decree 2010/974 (KKDF 15%)",
                    counselItems);
            case HOUSING_EXEMPT -> new TurkishCreditTaxPolicy(
                    0,
                    0,
                    false,
                    "Law No. 6502; statutory consumer housing exemption subject to collateral/purpose verification",
                    counselItems);
        };
    }
}
