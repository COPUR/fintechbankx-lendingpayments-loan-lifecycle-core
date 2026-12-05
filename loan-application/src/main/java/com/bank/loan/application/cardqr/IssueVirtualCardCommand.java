package com.bank.loan.application.cardqr;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@JsonIgnoreProperties(ignoreUnknown = false)
public record IssueVirtualCardCommand(
        @NotBlank String walletId,
        @NotBlank @Size(min = 2, max = 64) String cardholderAlias,
        @Min(100) long perTxLimitMinorUnits,
        @Min(100) long dailyLimitMinorUnits
) {
}
