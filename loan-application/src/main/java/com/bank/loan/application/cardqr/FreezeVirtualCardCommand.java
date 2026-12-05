package com.bank.loan.application.cardqr;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@JsonIgnoreProperties(ignoreUnknown = false)
public record FreezeVirtualCardCommand(
        @NotBlank @Size(min = 3, max = 160) String reason
) {
}
