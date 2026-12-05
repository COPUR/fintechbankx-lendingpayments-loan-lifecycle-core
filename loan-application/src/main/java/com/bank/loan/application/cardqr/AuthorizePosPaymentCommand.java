package com.bank.loan.application.cardqr;

import com.bank.loan.domain.cardqr.PosRail;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

@JsonIgnoreProperties(ignoreUnknown = false)
public record AuthorizePosPaymentCommand(
        @NotBlank String cardId,
        @NotBlank String merchantId,
        @NotBlank String terminalId,
        @NotBlank @Pattern(regexp = "^[0-9]{4}$") String mcc,
        @NotNull PosRail rail,
        String qrPayload,
        @Min(1) long amountMinorUnits,
        @NotBlank @Pattern(regexp = "^[A-Z]{3}$") String currency
) {
}
