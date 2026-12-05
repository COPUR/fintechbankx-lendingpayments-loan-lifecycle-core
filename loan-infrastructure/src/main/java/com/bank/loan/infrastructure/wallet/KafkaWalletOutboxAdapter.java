package com.bank.loan.infrastructure.wallet;

import com.bank.loan.application.wallet.WalletOutboxMessage;
import com.bank.loan.application.wallet.WalletOutboxPort;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Component
public class KafkaWalletOutboxAdapter implements WalletOutboxPort {

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final List<WalletOutboxMessage> outbox = new CopyOnWriteArrayList<>();

    public KafkaWalletOutboxAdapter(@Autowired(required = false) KafkaTemplate<String, String> kafkaTemplate) {
        this.kafkaTemplate = kafkaTemplate;
    }

    @Override
    public void enqueue(WalletOutboxMessage message) {
        if (kafkaTemplate == null) {
            outbox.add(message);
            return;
        }
        ProducerRecord<String, String> record = new ProducerRecord<>(
                message.ceType(),
                message.partitionKey(),
                message.payloadJson());
        addHeader(record, "ce_id", message.ceId());
        addHeader(record, "ce_type", message.ceType());
        addHeader(record, "ce_source", message.ceSource());
        addHeader(record, "ce_time", message.ceTime().toString());
        if (message.traceparent() != null && !message.traceparent().isBlank()) {
            addHeader(record, "traceparent", message.traceparent());
        }
        if (message.mandateId() != null && !message.mandateId().isBlank()) {
            addHeader(record, "mandateid", message.mandateId());
        }
        try {
            var future = kafkaTemplate.send(record);
            if (future != null) {
                future.get(5L, TimeUnit.SECONDS);
            }
            outbox.add(message);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while awaiting Kafka broker ACK", ex);
        } catch (ExecutionException | TimeoutException ex) {
            throw new IllegalStateException("Kafka broker ACK failed for outbox event " + message.ceId(), ex);
        }
    }

    public List<WalletOutboxMessage> snapshot() {
        return Collections.unmodifiableList(outbox);
    }

    private static void addHeader(ProducerRecord<String, String> record, String name, String value) {
        record.headers().add(name, value.getBytes(StandardCharsets.UTF_8));
    }
}
