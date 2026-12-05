package com.bank.loan.infrastructure.mcp;

import com.bank.loan.application.mcp.LendMcpOutboxMessage;
import com.bank.loan.application.mcp.LendMcpOutboxPort;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/**
 * Transactional CloudEvents 1.0 outbox adapter awaiting synchronous Kafka broker ACK
 * before marking an outbox message published.
 */
@Component
public class KafkaLendMcpOutboxAdapter implements LendMcpOutboxPort {

    private static final long BROKER_ACK_TIMEOUT_SECONDS = 10L;

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final Clock clock;
    private final List<LendMcpOutboxMessage> outbox = new CopyOnWriteArrayList<>();

    public KafkaLendMcpOutboxAdapter(
            @Autowired(required = false) KafkaTemplate<String, String> kafkaTemplate,
            @Autowired(required = false) Clock clock) {
        this.kafkaTemplate = kafkaTemplate;
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    @Override
    public void enqueueAndPublish(LendMcpOutboxMessage message) {
        Objects.requireNonNull(message, "message must not be null");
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
        addHeader(record, "ce_specversion", message.ceSpecversion());
        addHeader(record, "ce_source", message.ceSource());
        addHeader(record, "ce_time", message.ceTime().toString());
        addHeader(record, "traceparent", message.traceparent());
        addHeader(record, "mandateid", message.mandateId());

        try {
            kafkaTemplate.send(record).get(BROKER_ACK_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            outbox.add(message.markPublished(clock.instant()));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            outbox.add(message);
            throw new IllegalStateException(
                    "Interrupted awaiting Kafka broker ACK for " + message.ceId(), ex);
        } catch (ExecutionException | TimeoutException ex) {
            outbox.add(message);
            throw new IllegalStateException(
                    "Failed awaiting Kafka broker ACK for " + message.ceId(), ex);
        }
    }

    @Override
    public List<LendMcpOutboxMessage> snapshot() {
        return List.copyOf(outbox);
    }

    private static void addHeader(ProducerRecord<String, String> record, String key, String value) {
        record.headers().add(key, value.getBytes(StandardCharsets.UTF_8));
    }
}
