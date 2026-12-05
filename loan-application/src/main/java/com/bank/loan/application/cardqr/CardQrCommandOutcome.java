package com.bank.loan.application.cardqr;

public record CardQrCommandOutcome<T>(T value, boolean replayed) {
}
