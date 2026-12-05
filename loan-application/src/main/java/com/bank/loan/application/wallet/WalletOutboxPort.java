package com.bank.loan.application.wallet;

public interface WalletOutboxPort {

    void enqueue(WalletOutboxMessage message);
}
