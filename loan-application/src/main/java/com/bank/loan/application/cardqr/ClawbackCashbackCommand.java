package com.bank.loan.application.cardqr;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

@JsonIgnoreProperties(ignoreUnknown = false)
public record ClawbackCashbackCommand(
        @NotBlank String walletId,
        @NotBlank String campaignId,
        @NotBlank String purchaseOrderId,
        @Min(1) long clawbackAmountMinorUnits,
        @NotBlank @Pattern(regexp = "^[A-Z]{3}$") String currency,
        @NotBlank @Size(min = 3, max = 160) String reason
) {
}
