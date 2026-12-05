package com.bank.loan.application.cardqr;

import com.bank.loan.domain.cardqr.CashbackCategory;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

@JsonIgnoreProperties(ignoreUnknown = false)
public record EarnCashbackCommand(
        @NotBlank String walletId,
        @NotBlank String campaignId,
        @NotBlank String purchaseOrderId,
        @Min(1) long purchaseAmountMinorUnits,
        @NotBlank @Pattern(regexp = "^[A-Z]{3}$") String currency,
        @NotNull CashbackCategory category
) {
}
