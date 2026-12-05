package com.bank.loan.application.compliance;

import com.bank.loan.domain.compliance.LoanPurposeCategory;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record CreateDisclosureCommand(
        @NotBlank @Size(min = 3, max = 64) String customerRef,
        @NotNull LoanPurposeCategory loanPurpose,
        @NotNull @Min(100) Long principalMinor,
        @NotNull @Min(1) @Max(120) Integer termMonths,
        @NotNull @Min(0) @Max(5000) Integer nominalMonthlyRateBps,
        @NotNull @Min(0) Long originationFeeMinor,
        @NotBlank @Pattern(regexp = "TRY") String currency,
        @Min(0) @Max(10000) Integer bsmvBpsOverride,
        @Min(0) @Max(10000) Integer kkdfBpsOverride,
        Boolean kkdfAppliesToOriginationFee
) {
}
