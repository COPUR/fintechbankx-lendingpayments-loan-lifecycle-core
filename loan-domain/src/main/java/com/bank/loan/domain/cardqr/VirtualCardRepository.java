package com.bank.loan.domain.cardqr;

import java.util.Optional;

public interface VirtualCardRepository {

    VirtualCard save(VirtualCard card);

    Optional<VirtualCard> findById(String cardId);
}
