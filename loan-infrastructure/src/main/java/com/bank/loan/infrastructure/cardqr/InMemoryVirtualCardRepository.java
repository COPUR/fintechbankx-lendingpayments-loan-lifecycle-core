package com.bank.loan.infrastructure.cardqr;

import com.bank.loan.domain.cardqr.VirtualCard;
import com.bank.loan.domain.cardqr.VirtualCardRepository;
import org.springframework.stereotype.Repository;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Repository
public class InMemoryVirtualCardRepository implements VirtualCardRepository {

    private final Map<String, VirtualCard> store = new ConcurrentHashMap<>();

    @Override
    public VirtualCard save(VirtualCard card) {
        store.put(card.getCardId(), card);
        return card;
    }

    @Override
    public Optional<VirtualCard> findById(String cardId) {
        return Optional.ofNullable(store.get(cardId));
    }
}
