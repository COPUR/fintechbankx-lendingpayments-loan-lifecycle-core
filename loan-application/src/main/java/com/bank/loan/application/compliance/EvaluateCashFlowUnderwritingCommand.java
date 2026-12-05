package com.bank.loan.application.compliance;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record EvaluateCashFlowUnderwritingCommand(
        @NotBlank @Size(min = 3, max = 64) String customerRef,
        @NotNull @Min(100) Long requestedPrincipalMinor,
        @NotNull @Min(1) @Max(120) Integer termMonths,
        @NotNull @Min(0) @Max(5000) Integer nominalMonthlyRateBps,
        @NotBlank @Pattern(regexp = "TRY") String currency,
        @NotNull @Min(30) @Max(365) Integer lookbackDays,
        @NotNull Boolean walletHistoryConsentGranted,
        @Size(max = 64) String consentId
) {
}
