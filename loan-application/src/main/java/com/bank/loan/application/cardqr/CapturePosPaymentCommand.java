package com.bank.loan.application.cardqr;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

@JsonIgnoreProperties(ignoreUnknown = false)
public record CapturePosPaymentCommand(
        @Min(1) long captureAmountMinorUnits,
        @NotBlank String settlementRef
) {
}
