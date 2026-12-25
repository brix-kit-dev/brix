/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.kafka;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.InvalidRecordException;
import org.apache.kafka.common.errors.AuthenticationException;
import org.apache.kafka.common.errors.AuthorizationException;
import org.apache.kafka.common.errors.CorruptRecordException;
import org.apache.kafka.common.errors.InvalidTopicException;
import org.apache.kafka.common.errors.OutOfOrderSequenceException;
import org.apache.kafka.common.errors.RecordBatchTooLargeException;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.errors.RetriableException;
import org.apache.kafka.common.errors.SerializationException;
import org.apache.kafka.common.header.Headers;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;
import io.runtime.orchestrator.outbox.OutboxTransport;
import io.runtime.orchestrator.outbox.OutboxTransportException;

/**
 * Kafka transport for canonical outbox messages.
 * <p>This L2C adapter maps the already validated canonical envelope to a Kafka
 * record on the event type's topic {@code brix.event.<eventType>} (Kafka design D18), or a command on its command
 * type's topic {@code brix.command.<commandType>} (§14 K22), keyed by the
 * partition key. It does not own Outbox state, does not decide reliability, and does
 * not rewrite message or event identity.</p>
 * <p>It is ready while the broker answers, so the relay claims nothing while Kafka cannot be reached and
 * waiting spends no attempts (D21). A failure says why Kafka did not take the record, and the relay acts on that
 * (standard-link plan §10.28):</p>
 * <ul>
 *   <li>a record Kafka can never take (too large, an invalid topic or record) fails permanently, so the relay parks
 *       it at once instead of holding its key back for every retry;</li>
 *   <li>brokers that cannot take writes now (too few replicas, no leader, a send that timed out, a topic that cannot
 *       be prepared) or that refuse this client (an ACL, its identity) are no fault of the message: it waits without
 *       spending an attempt, its type waits with it, and a broker fault makes the broker probe again before the
 *       relay's next readiness check;</li>
 *   <li>any other failure spends an attempt.</li>
 * </ul>
 * <p>The producer gives up on a record within the publish timeout ({@code delivery.timeout.ms}), and
 * {@link #publish} waits a little longer than that, so a send reported as failed is not still under way. The broker
 * does not create topics by itself, so the transport makes sure an event type's topic exists before its first
 * send.</p>
 *
 * @author Brix Platform Authors
 * @since 3.0.10
 */
public final class CanonicalKafkaOutboxTransport implements OutboxTransport {

    private static final Logger log = LoggerFactory.getLogger(CanonicalKafkaOutboxTransport.class);

    private static final String ERROR_PAYLOAD_INVALID = "KAFKA_PAYLOAD_INVALID";
    private static final String ERROR_TOPIC_INVALID = "KAFKA_TOPIC_INVALID";
    private static final String ERROR_TOPIC_UNAVAILABLE = "KAFKA_TOPIC_UNAVAILABLE";
    /** A topic exists with fewer partitions than the production profile needs: the message waits for it. */
    private static final String ERROR_TOPIC_PARTITIONS = "KAFKA_TOPIC_PARTITIONS";
    private static final String ERROR_INTERRUPTED = "KAFKA_SEND_INTERRUPTED";
    private static final String ERROR_FAILED = "KAFKA_SEND_FAILED";
    private static final String ERROR_TIMEOUT = "KAFKA_SEND_TIMEOUT";
    private static final String ERROR_REJECTED = "KAFKA_RECORD_REJECTED";
    /** The brokers cannot take writes now, such as too few replicas or no leader. */
    private static final String ERROR_BROKER_UNAVAILABLE = "KAFKA_BROKER_UNAVAILABLE";
    /** The brokers refuse this client: an ACL or its identity. */
    private static final String ERROR_ACCESS_DENIED = "KAFKA_ACCESS_DENIED";
    private static final String ERROR_KIND_UNSUPPORTED = "KAFKA_KIND_UNSUPPORTED";

    /** How much longer than the producer's own delivery timeout the transport waits for its verdict. */
    static final Duration VERDICT_MARGIN = Duration.ofSeconds(5);

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final KafkaEventTopics topics;
    private final KafkaEventBroker broker;
    private final CanonicalEnvelopeCodec envelopes;
    private final Duration publishTimeout;

    /**
     * Creates a canonical Kafka transport.
     *
     * @param kafkaTemplate Kafka template
     * @param topics topic names
     * @param broker the broker's reachability and topics
     * @param objectMapper JSON mapper
     * @param publishTimeout broker send timeout
     */
    public CanonicalKafkaOutboxTransport(
            KafkaTemplate<String, String> kafkaTemplate,
            KafkaEventTopics topics,
            KafkaEventBroker broker,
            ObjectMapper objectMapper,
            Duration publishTimeout) {
        this.kafkaTemplate = Objects.requireNonNull(kafkaTemplate, "kafkaTemplate must not be null");
        this.topics = Objects.requireNonNull(topics, "topics must not be null");
        this.broker = Objects.requireNonNull(broker, "broker must not be null");
        this.envelopes = new CanonicalEnvelopeCodec(Objects.requireNonNull(objectMapper, "objectMapper must not be null"));
        if (publishTimeout == null || publishTimeout.isZero() || publishTimeout.isNegative()) {
            throw new IllegalArgumentException("publishTimeout must be positive");
        }
        this.publishTimeout = publishTimeout;
    }

    /** Ready while the broker answers; until then the relay waits without claiming. */
    @Override
    public boolean ready() {
        return broker.reachable();
    }

    @Override
    public void publish(CanonicalOutboxMessage message) {
        ProducerRecord<String, String> record = prepare(message);
        try {
            kafkaTemplate.send(record).get(publishTimeout.plus(VERDICT_MARGIN).toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new OutboxTransportException(ERROR_INTERRUPTED, "Kafka outbox publish interrupted", ex);
        } catch (ExecutionException | KafkaException | org.apache.kafka.common.KafkaException ex) {
            // What the producer finds before it queues the record, such as a record too large, KafkaTemplate throws.
            throw told(message, refused(ex));
        } catch (TimeoutException ex) {
            broker.suspect();
            throw told(message, OutboxTransportException.typeUnavailable(ERROR_TIMEOUT, "Kafka outbox publish timed out",
                ex));
        }
    }

    /** Logs why Kafka did not take a message of the outbox: the relay keeps the code only. */
    private static OutboxTransportException told(CanonicalOutboxMessage message, OutboxTransportException failure) {
        log.warn("event=kafka.send_failed type={} message_id={} code={}", message.messageType(), message.messageId(),
            failure.errorCode(), failure);
        return failure;
    }

    /**
     * Hands the record to the producer, which sends it from its own thread and says what became of it within the
     * publish timeout. This thread still waits for a topic the transport has not seen yet, and for the producer: for
     * the topic's partitions, and for room among the records it holds.
     */
    @Override
    public CompletionStage<Void> publishAsync(CanonicalOutboxMessage message) {
        ProducerRecord<String, String> record = prepare(message);
        try {
            return kafkaTemplate.send(record).handle((taken, failure) -> {
                if (failure != null) {
                    // On the producer's own thread: asking the broker again would keep every other record waiting.
                    throw refusal(failure);
                }
                return null;
            });
        } catch (KafkaException | org.apache.kafka.common.KafkaException ex) {
            throw refused(ex);
        }
    }

    /** Makes sure the message's topic exists and builds its record. */
    private ProducerRecord<String, String> prepare(CanonicalOutboxMessage message) {
        Objects.requireNonNull(message, "message must not be null");
        boolean command = "COMMAND".equals(message.messageKind());
        if (!command && !"EVENT".equals(message.messageKind())) {
            throw new OutboxTransportException(ERROR_KIND_UNSUPPORTED,
                "Kafka carries canonical events and commands, not " + message.messageKind(), null, true);
        }
        String topic;
        try {
            topic = command ? topics.commandTopic(message.messageType()) : topics.eventTopic(message.messageType());
        } catch (IllegalArgumentException invalid) {
            throw new OutboxTransportException(ERROR_TOPIC_INVALID, invalid.getMessage(), invalid, true);
        }
        try {
            if (command) {
                broker.ensureCommandTopics(Set.of(message.messageType()));
            } else {
                broker.ensureEventTopics(Set.of(message.messageType()));
            }
        } catch (KafkaTopicPartitionsException tooFew) {
            // A configuration the operator fixes, not a failure of this message: it waits without spending an attempt
            // (standard-link plan point 5).
            throw OutboxTransportException.typeUnavailable(ERROR_TOPIC_PARTITIONS, "Kafka topic " + topic
                + " has too few partitions", tooFew);
        } catch (IllegalStateException unavailable) {
            if (kafkaCause(unavailable) instanceof InvalidTopicException invalid) {
                // Such as a name that collides with another topic's: no wait can help.
                throw new OutboxTransportException(ERROR_TOPIC_INVALID, invalid.getMessage(), invalid, true);
            }
            broker.suspect();
            throw OutboxTransportException.typeUnavailable(ERROR_TOPIC_UNAVAILABLE, "Kafka topic " + topic
                + " is not available", unavailable);
        }
        return new ProducerRecord<>(
            topic,
            null,
            message.partitionKey(),
            writeEnvelope(message),
            trace(message));
    }

    /** Says why Kafka did not take the record, and has the broker asked again when it is the broker's fault. */
    private OutboxTransportException refused(Throwable failure) {
        if (brokerFault(kafkaCause(failure))) {
            broker.suspect();
        }
        return refusal(failure);
    }

    /** Says why Kafka did not take the record. */
    private static OutboxTransportException refusal(Throwable failure) {
        Throwable cause = kafkaCause(failure);
        String name = cause.getClass().getSimpleName();
        if (neverAccepted(cause)) {
            return new OutboxTransportException(ERROR_REJECTED, "Kafka cannot take this record: " + name, cause, true);
        }
        if (cause instanceof AuthorizationException || cause instanceof AuthenticationException) {
            return OutboxTransportException.typeUnavailable(ERROR_ACCESS_DENIED, "Kafka refuses this client: " + name, cause);
        }
        if (brokerFault(cause)) {
            return OutboxTransportException.typeUnavailable(
                cause instanceof org.apache.kafka.common.errors.TimeoutException ? ERROR_TIMEOUT : ERROR_BROKER_UNAVAILABLE,
                "Kafka cannot take writes now: " + name, cause);
        }
        return new OutboxTransportException(ERROR_FAILED, "Kafka outbox publish failed", cause);
    }

    /** KafkaTemplate wraps what the producer reports, so Kafka's own failure lies at the end of the causes. */
    private static Throwable kafkaCause(Throwable failure) {
        Throwable found = failure;
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof org.apache.kafka.common.KafkaException) {
                found = cause;
            }
        }
        return found;
    }

    /**
     * Whether the brokers cannot take writes now, which says nothing about the record. After a lost replica the broker
     * may not know the producer's sequence any more: KafkaTemplate then replaces the producer, and the next send goes.
     */
    private static boolean brokerFault(Throwable cause) {
        return cause instanceof RetriableException && !(cause instanceof CorruptRecordException)
            || cause instanceof OutOfOrderSequenceException;
    }

    private static boolean neverAccepted(Throwable cause) {
        return cause instanceof RecordTooLargeException
            || cause instanceof RecordBatchTooLargeException
            || cause instanceof InvalidTopicException
            || cause instanceof InvalidRecordException
            || cause instanceof SerializationException;
    }

    private String writeEnvelope(CanonicalOutboxMessage message) {
        try {
            return envelopes.write(message);
        } catch (JacksonException ex) {
            throw new OutboxTransportException(ERROR_PAYLOAD_INVALID, "Canonical outbox payload is not valid JSON", ex,
                true);
        }
    }

    /**
     * The record's headers: its W3C trace context, where tracing tools look for it (root BRX-RS-OTEL-002, OTEL-005).
     * Everything else a message says is in its envelope, the record's value, and only there (convergence list point
     * 45z).
     */
    private static Headers trace(CanonicalOutboxMessage message) {
        RecordHeaders headers = new RecordHeaders();
        add(headers, "traceparent", message.traceparent());
        add(headers, "tracestate", message.tracestate());
        return headers;
    }

    private static void add(Headers headers, String key, String value) {
        if (value != null && !value.isBlank()) {
            headers.add(key, value.getBytes(StandardCharsets.UTF_8));
        }
    }
}
