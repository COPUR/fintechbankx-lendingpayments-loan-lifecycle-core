package com.bank.loan.infrastructure.compliance;

import com.bank.loan.application.compliance.ComplianceOutboxMessage;
import com.bank.loan.application.compliance.ComplianceOutboxPort;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

@Component
public class KafkaComplianceOutboxAdapter implements ComplianceOutboxPort {

    private static final long BROKER_ACK_TIMEOUT_SECONDS = 5L;

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final List<ComplianceOutboxMessage> outbox = new CopyOnWriteArrayList<>();

    public KafkaComplianceOutboxAdapter(
            @Autowired(required = false) KafkaTemplate<String, String> kafkaTemplate
    ) {
        this.kafkaTemplate = kafkaTemplate;
    }

    @Override
    public void enqueue(ComplianceOutboxMessage message) {
        outbox.add(message);
        if (kafkaTemplate == null) {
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
        addHeader(record, "ce_subject", message.ceSubject());
        addHeader(record, "traceparent", message.traceparent());
        addHeader(record, "dataclass", message.dataclass());
        addHeader(record, "tenant_id", message.tenantId());
        if (message.mandateId() != null && !message.mandateId().isBlank()) {
            addHeader(record, "mandateid", message.mandateId());
        }
        try {
            kafkaTemplate.send(record).get(BROKER_ACK_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted waiting for Kafka broker ACK", ex);
        } catch (Exception ex) {
            throw new IllegalStateException(
                    "Kafka outbox publish failed waiting for broker ACK on topic " + message.ceType(), ex);
        }
    }

    public List<ComplianceOutboxMessage> snapshot() {
        return Collections.unmodifiableList(outbox);
    }

    private static void addHeader(ProducerRecord<String, String> record, String name, String value) {
        record.headers().add(name, value.getBytes(StandardCharsets.UTF_8));
    }
}
