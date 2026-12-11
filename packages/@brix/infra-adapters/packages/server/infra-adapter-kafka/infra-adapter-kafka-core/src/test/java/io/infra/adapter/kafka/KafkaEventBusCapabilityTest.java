/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.RecordTooLargeException;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import tools.jackson.core.json.JsonWriteFeature;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.cfg.EnumFeature;
import tools.jackson.databind.json.JsonMapper;

import io.runtime.orchestrator.event.PayloadLimit;
import io.runtime.orchestrator.event.conformance.ConformanceWorld;
import io.runtime.orchestrator.event.conformance.RecordingMessageTracing;
import io.runtime.orchestrator.tracing.MessageTracing;
import io.runtime.orchestrator.outbox.OutboxTransportException;
import io.runtime.sdk.capability.EventPublishException;
import io.runtime.sdk.error.ErrorCategory;
import io.runtime.sdk.event.DomainEvent;
import io.runtime.sdk.event.EventReliability;
import io.runtime.sdk.event.IntegrationEvent;

/**
 * The direct bus carries BEST_EFFORT integration events as canonical envelopes on {@code brix.event.<eventType>}
 * and refuses what must go through an outbox (Kafka design §13 K2; root BRX-RS-MESSAGE-019, MESSAGE-022).
 */
@ExtendWith(MockitoExtension.class)
class KafkaEventBusCapabilityTest {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";

    @Mock
    private KafkaTemplate<String, String> kafkaTemplate;

    @Mock
    private KafkaEventBroker broker;

    @Captor
    private ArgumentCaptor<ProducerRecord<String, String>> recordCaptor;

    private final ObjectMapper json = JsonMapper.builder().configureForJackson2()
        .disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS).build();
    private Map<String, EventReliability> declared = Map.of();
    private KafkaEventBusCapability bus;

    /** A legacy event that defines no typed payload. */
    public static final class MessageSentEvent extends IntegrationEvent {

        private final String messageId;

        MessageSentEvent(String tenantId, String messageId) {
            super("app-messenger", 1, tenantId);
            this.messageId = messageId;
        }

        public String getMessageId() {
            return messageId;
        }

        @Override
        public String getRoutingKey() {
            return "message:" + messageId;
        }
    }

    /** An event with a typed payload. */
    public static final class AvatarUploadedEvent extends IntegrationEvent {

        AvatarUploadedEvent() {
            super("app-storage");
        }

        @Override
        public String getRoutingKey() {
            return "user:7";
        }

        @Override
        public Object payload() {
            return Map.of("userId", 7, "objectKey", "avatars/7.png");
        }
    }

    /** A status whose {@code toString()} is not its name. */
    public enum PaymentStatus {
        PARTLY_PAID;

        @Override
        public String toString() {
            return "partly paid";
        }
    }

    /**
     * A typed payload with a decimal, an enum and a member without a value.
     *
     * @param amount the amount paid
     * @param status the invoice's status
     * @param note a note, absent here
     */
    public record InvoicePaid(BigDecimal amount, PaymentStatus status, String note) {
    }

    /** An event with that payload. */
    public static final class InvoicePaidEvent extends IntegrationEvent {

        InvoicePaidEvent() {
            super("app-billing");
        }

        @Override
        public String getRoutingKey() {
            return "invoice:9";
        }

        @Override
        public Object payload() {
            return new InvoicePaid(new BigDecimal("10.50"), PaymentStatus.PARTLY_PAID, null);
        }
    }

    /**
     * A payload whose member cannot be read, as a getter that fails.
     *
     * @param objectKey the key it would carry
     */
    public record Unwritable(String objectKey) {
        @Override
        public String objectKey() {
            throw new IllegalStateException("the member cannot be read");
        }
    }

    @BeforeEach
    void setUp() {
        bus = new KafkaEventBusCapability(kafkaTemplate, new KafkaEventTopics("prod-"), broker, json, "enterprise-shell",
            () -> Optional.of("910001"), eventType -> Optional.ofNullable(declared.get(eventType)), null,
            MessageTracing.NOOP);
    }

    @Test
    void aBestEffortEventIsACanonicalEnvelopeOnItsTypesTopic() throws Exception {
        sendSucceeds();
        MessageSentEvent event = new MessageSentEvent("910001", "m-1");
        event.setTraceId(TRACE_ID);

        bus.publishIntegration(event);

        verify(broker).ensureEventTopics(Set.of("MessageSent"));
        verify(kafkaTemplate).send(recordCaptor.capture());
        ProducerRecord<String, String> record = recordCaptor.getValue();
        assertThat(record.topic()).isEqualTo("prod-brix.event.MessageSent");
        assertThat(record.key()).isEqualTo("message:m-1");
        Map<String, Object> envelope = json.readValue(record.value(), new TypeReference<>() {
        });
        assertThat(envelope).containsEntry("eventId", event.getEventId())
            .containsEntry("eventType", "MessageSent")
            .containsEntry("reliability", "BEST_EFFORT")
            .containsEntry("producerPluginId", "app-messenger")
            .containsEntry("scope", "TENANT")
            .containsEntry("tenantId", 910001)
            .containsEntry("schemaVersion", "1.0.0")
            .containsEntry("partitionKey", "message:m-1");
        assertThat((String) envelope.get("traceparent")).startsWith("00-" + TRACE_ID + "-").endsWith("-01");
        @SuppressWarnings("unchecked")
        Map<String, Object> payload = (Map<String, Object>) envelope.get("payload");
        assertThat(payload).as("a legacy event is sent as it serializes").containsEntry("messageId", "m-1");
    }

    @Test
    void thePayloadIsWrittenByThePayloadCodecWhateverMapperWritesTheEnvelope() {
        // Standard-link plan D231, D236: the direct bus writes its payloads as every outbox does. Here a mapper that
        // writes numbers as strings and enums by toString writes the envelope's own fields, never the payload.
        sendSucceeds();
        ObjectMapper envelopeOnly = JsonMapper.builder().configureForJackson2()
            .disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS)
            .enable(JsonWriteFeature.WRITE_NUMBERS_AS_STRINGS)
            .enable(EnumFeature.WRITE_ENUMS_USING_TO_STRING)
            .build();
        KafkaEventBusCapability other = new KafkaEventBusCapability(kafkaTemplate, new KafkaEventTopics("prod-"),
            broker, envelopeOnly, "enterprise-shell", () -> Optional.of("910001"), eventType -> Optional.empty(), null,
            MessageTracing.NOOP);

        other.publishIntegration(new InvoicePaidEvent());

        verify(kafkaTemplate).send(recordCaptor.capture());
        assertThat(recordCaptor.getValue().value())
            .as("the amount keeps its scale, the enum is its name and the member without a value is left out")
            .contains("\"payload\":{\"amount\":10.50,\"status\":\"PARTLY_PAID\"}");
    }

    @Test
    void aTypedPayloadIsSentAsThePayload() throws Exception {
        sendSucceeds();

        AvatarUploadedEvent event = new AvatarUploadedEvent();

        bus.publishIntegration(event);

        verify(kafkaTemplate).send(recordCaptor.capture());
        Map<String, Object> envelope = json.readValue(recordCaptor.getValue().value(), new TypeReference<>() {
        });
        assertThat(envelope.get("payload")).isEqualTo(Map.of("userId", 7, "objectKey", "avatars/7.png"));
        assertThat(envelope).as("the caller's tenant fills an event that carries none")
            .containsEntry("scope", "TENANT").containsEntry("tenantId", 910001);
        assertThat((String) envelope.get("traceparent")).as("a trace id made up as a UUID still starts a trace")
            .startsWith("00-" + event.getTraceId().replace("-", "") + "-");
    }

    @Test
    void anEventIsSentInItsProducerSpan() throws Exception {
        // Kafka design §13 K8: with a tracing adapter the envelope carries the PRODUCER span's context.
        sendSucceeds();
        RecordingMessageTracing tracing = new RecordingMessageTracing();
        bus = new KafkaEventBusCapability(kafkaTemplate, new KafkaEventTopics(""), broker, json, "enterprise-shell",
            () -> Optional.of("910001"), eventType -> Optional.empty(), null, tracing);

        bus.publishIntegration(new MessageSentEvent("910001", "m-1"));

        verify(kafkaTemplate).send(recordCaptor.capture());
        Map<String, Object> envelope = json.readValue(recordCaptor.getValue().value(), new TypeReference<>() {
        });
        RecordingMessageTracing.Recorded span = tracing.spans(RecordingMessageTracing.PRODUCER).get(0);
        assertThat(envelope.get("traceparent")).isEqualTo(span.traceparent());
        assertThat(span.failed()).isFalse();
    }

    @Test
    void anEventNeedsATenant() {
        bus = new KafkaEventBusCapability(kafkaTemplate, new KafkaEventTopics(""), broker, json, "enterprise-shell",
            Optional::empty, eventType -> Optional.empty(), null, MessageTracing.NOOP);

        AvatarUploadedEvent event = new AvatarUploadedEvent();

        // Standard-link plan queue item 37, D241: the event's own defect, with a code, where it was an
        // IllegalArgumentException that answered platform.unknown.
        assertRefused(refusal(() -> bus.publishIntegration(event)), EventPublishException.Code.INVALID_EVENT,
            "app-storage", event, "tenant_missing");
        verify(kafkaTemplate, never()).send(any(ProducerRecord.class));
    }

    @Test
    void anEventTypeAManifestDeclaresCriticalGoesThroughItsOwnersBus() {
        declared = Map.of("MessageSent", EventReliability.CRITICAL);
        MessageSentEvent event = new MessageSentEvent("910001", "m-1");

        assertRefused(refusal(() -> bus.publishIntegration(event)), EventPublishException.Code.UNDECLARED_EVENT,
            "app-messenger", event, "declared_by_plugin");
        verify(kafkaTemplate, never()).send(any(ProducerRecord.class));
    }

    @Test
    void anEventTypeAPluginDeclaresIsRefusedEvenWhenBestEffort() {
        // Kafka design §14 K21: this bus takes the producer and tenant the event names, so it cannot carry a type a
        // plugin declares; that plugin's own bus binds them.
        declared = Map.of("MessageSent", EventReliability.BEST_EFFORT);
        MessageSentEvent event = new MessageSentEvent("910001", "m-1");

        assertRefused(refusal(() -> bus.publishIntegration(event)), EventPublishException.Code.UNDECLARED_EVENT,
            "app-messenger", event, "declared_by_plugin");
        verify(kafkaTemplate, never()).send(any(ProducerRecord.class));
    }

    @Test
    void aTenantThatIsNoTenantIdIsRefused() {
        MessageSentEvent event = new MessageSentEvent("default", "m-1");

        // The line says which check refused the event, never the value it refused.
        assertRefused(refusal(() -> bus.publishIntegration(event)), EventPublishException.Code.INVALID_EVENT,
            "app-messenger", event, "tenant_not_numeric");
        verify(kafkaTemplate, never()).send(any(ProducerRecord.class));
    }

    @Test
    void aTopicThatCannotBePreparedFailsThePublish() {
        doThrow(new IllegalStateException("broker unavailable")).when(broker).ensureEventTopics(any());
        MessageSentEvent event = new MessageSentEvent("910001", "m-1");

        Refusal refusal = refusal(() -> bus.publishIntegration(event));

        // The broker may take it later: UNAVAILABLE, which an endpoint answers 503 (D241).
        assertRefused(refusal, EventPublishException.Code.SEND_FAILED, "app-messenger", event,
            "kafka_topic_unavailable");
        assertThat(refusal.exception().errorCode().category()).isEqualTo(ErrorCategory.UNAVAILABLE);
        assertThat(refusal.exception().getCause()).isInstanceOf(OutboxTransportException.class);
        verify(kafkaTemplate, never()).send(any(ProducerRecord.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aSendTheBrokerRefusesFailsThePublish() {
        CompletableFuture<SendResult<String, String>> refused = new CompletableFuture<>();
        refused.completeExceptionally(new IllegalStateException("broker refused"));
        when(kafkaTemplate.send(any(ProducerRecord.class))).thenReturn(refused);
        MessageSentEvent event = new MessageSentEvent("910001", "m-1");

        assertRefused(refusal(() -> bus.publishIntegration(event)), EventPublishException.Code.SEND_FAILED,
            "app-messenger", event, "kafka_send_failed");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aRecordKafkaCanNeverTakeIsTheEventsOwnDefect() {
        // A permanent refusal: no later send can succeed, so the event is invalid rather than the broker unavailable
        // (standard-link plan queue item 37, D241).
        CompletableFuture<SendResult<String, String>> tooLarge = new CompletableFuture<>();
        tooLarge.completeExceptionally(new RecordTooLargeException("the record is too large"));
        when(kafkaTemplate.send(any(ProducerRecord.class))).thenReturn(tooLarge);
        MessageSentEvent event = new MessageSentEvent("910001", "m-1");

        Refusal refusal = refusal(() -> bus.publishIntegration(event));

        assertRefused(refusal, EventPublishException.Code.INVALID_EVENT, "app-messenger", event,
            "kafka_record_rejected");
        assertThat(((OutboxTransportException) refusal.exception().getCause()).permanent()).isTrue();
    }

    @Test
    void anEventThatMakesNoValidEnvelopeIsRefused() {
        IntegrationEvent nameless = new IntegrationEvent("app-storage") {
            @Override
            public String eventTypeId() {
                return " ";
            }

            @Override
            public String getRoutingKey() {
                return "user:7";
            }

            @Override
            public Object payload() {
                return Map.of("userId", 7);
            }
        };

        Refusal refusal = refusal(() -> bus.publishIntegration(nameless));

        assertRefused(refusal, EventPublishException.Code.INVALID_EVENT, "app-storage", nameless, "envelope_invalid");
        assertThat(refusal.exception().getCause()).isInstanceOf(IllegalArgumentException.class);
        verify(kafkaTemplate, never()).send(any(ProducerRecord.class));
    }

    @Test
    void aPayloadThatDoesNotWriteIsRefused() {
        IntegrationEvent unwritable = new IntegrationEvent("app-storage") {
            @Override
            public String eventTypeId() {
                return "AvatarUploaded";
            }

            @Override
            public String getRoutingKey() {
                return "user:7";
            }

            @Override
            public Object payload() {
                return new Unwritable("avatars/7.png");
            }
        };

        Refusal refusal = refusal(() -> bus.publishIntegration(unwritable));

        assertRefused(refusal, EventPublishException.Code.PAYLOAD_INVALID, "app-storage", unwritable,
            "payload_unwritable");
        verify(kafkaTemplate, never()).send(any(ProducerRecord.class));
    }

    @Test
    void aPayloadOverTheLimitAsWrittenOrAsCarriedIsRefusedWithItsSizeAndTheLimit() {
        // Standard-link plan D241, D242: 262,144 UTF-8 bytes at most. {"note":"..."} takes 11 bytes around its text.
        IntegrationEvent oneByteMore = avatar(Map.of("note",
            ConformanceWorld.textOfBytes(PayloadLimit.MAX_BYTES + 1 - 11)));

        Refusal refusal = refusal(() -> bus.publishIntegration(oneByteMore));

        assertThat(refusal.exception().errorCode()).isSameAs(EventPublishException.Code.PAYLOAD_TOO_LARGE);
        assertThat(refusal.exception().safeParameters())
            .isEqualTo(Map.of("eventType", "AvatarUploaded", "size", "262145", "limit", "262144"));
        assertThat(refusal.exception().getCause()).isNull();
        assertThat(refusal.warnings()).containsExactly("event=event.publish_refused code=event.payload_too_large"
            + " owner=app-storage type=AvatarUploaded event_id=" + oneByteMore.getEventId()
            + " reason=payload_too_large size=262145 limit=262144");

        // Java writes 1.0E300 in 7 bytes and the envelope carries its 301 digits: {"values":[...]} around 900 of them.
        Refusal asCarried = refusal(() -> bus.publishIntegration(
            avatar(Map.of("values", Collections.nCopies(900, 1.0E300)))));

        assertThat(asCarried.exception().errorCode()).isSameAs(EventPublishException.Code.PAYLOAD_TOO_LARGE);
        assertThat(asCarried.exception().safeParameters()).containsEntry("size", String.valueOf(13 + 900 * 301 + 899));
        verify(kafkaTemplate, never()).send(any(ProducerRecord.class));
    }

    @Test
    void aPayloadOfExactlyTheLimitIsSentWhole() {
        sendSucceeds();
        String note = ConformanceWorld.textOfBytes(PayloadLimit.MAX_BYTES - 11);

        bus.publishIntegration(avatar(Map.of("note", note)));

        verify(kafkaTemplate).send(recordCaptor.capture());
        assertThat(recordCaptor.getValue().value()).contains("\"payload\":{\"note\":\"" + note + "\"}");
    }

    @Test
    void aPayloadThatDoesNotReadBackIsRefused() {
        // D242: the codec writes a number of any length, its reader takes 1,000 digits at most, so such a payload can
        // be neither measured as carried nor carried.
        IntegrationEvent unreadable = avatar(Map.of("value", new BigDecimal("1E+1000")));

        Refusal refusal = refusal(() -> bus.publishIntegration(unreadable));

        assertRefused(refusal, EventPublishException.Code.PAYLOAD_INVALID, "app-storage", unreadable,
            "payload_unreadable");
        assertThat(refusal.exception().getCause()).as("the cause may quote the payload").isNull();
        verify(kafkaTemplate, never()).send(any(ProducerRecord.class));
    }

    @Test
    void aDomainEventStaysInsideItsPlugin() {
        DomainEvent event = new DomainEvent() {
            @Override
            public String getAggregateId() {
                return "booking-1";
            }

            @Override
            public String getAggregateType() {
                return "Booking";
            }
        };

        Refusal refusal = refusal(() -> bus.publish(event));

        assertThat(refusal.exception().errorCode()).isSameAs(EventPublishException.Code.INVALID_EVENT);
        assertThat(refusal.exception().safeParameters()).as("a domain event declares no type").isEmpty();
        assertThat(refusal.warnings()).containsExactly("event=event.publish_refused code=event.invalid"
            + " owner=enterprise-shell type=" + event.getEventType() + " event_id=" + event.getEventId()
            + " reason=domain_event");
        verify(kafkaTemplate, never()).send(any(ProducerRecord.class));
    }

    /** An AvatarUploaded event of the app-storage module with the given payload. */
    private static IntegrationEvent avatar(Object payload) {
        return new IntegrationEvent("app-storage") {
            @Override
            public String eventTypeId() {
                return "AvatarUploaded";
            }

            @Override
            public String getRoutingKey() {
                return "user:7";
            }

            @Override
            public Object payload() {
                return payload;
            }
        };
    }

    /** What the bus threw and the WARN lines it logged. */
    private record Refusal(EventPublishException exception, List<String> warnings) {
    }

    /** Runs the work, which the bus must refuse, and keeps the WARN lines the bus logs meanwhile. */
    private static Refusal refusal(Runnable work) {
        Logger logger = (Logger) LoggerFactory.getLogger(KafkaEventBusCapability.class);
        ListAppender<ILoggingEvent> logged = new ListAppender<>();
        logged.start();
        logger.addAppender(logged);
        try {
            Throwable thrown = catchThrowable(work::run);
            assertThat(thrown).isInstanceOf(EventPublishException.class);
            return new Refusal((EventPublishException) thrown, logged.list.stream()
                .filter(line -> line.getLevel() == Level.WARN).map(ILoggingEvent::getFormattedMessage).toList());
        } finally {
            logger.detachAppender(logged);
        }
    }

    /**
     * The bus refused the event with the code, the event's type as the one safe parameter, and one WARN line with the
     * producer and the reason (standard-link plan queue item 37, D241).
     */
    private static void assertRefused(Refusal refusal, EventPublishException.Code code, String producer,
            IntegrationEvent event, String reason) {
        assertThat(refusal.exception().errorCode()).isSameAs(code);
        assertThat(refusal.exception().safeParameters()).isEqualTo(Map.of("eventType", event.eventTypeId()));
        assertThat(refusal.warnings()).containsExactly("event=event.publish_refused code=" + code.wireCode()
            + " owner=" + producer + " type=" + event.eventTypeId() + " event_id=" + event.getEventId()
            + " reason=" + reason);
    }

    @SuppressWarnings("unchecked")
    private void sendSucceeds() {
        RecordMetadata metadata = new RecordMetadata(new TopicPartition("t", 0), 0L, 0, 0L, 0, 0);
        when(kafkaTemplate.send(any(ProducerRecord.class)))
            .thenReturn(CompletableFuture.completedFuture(new SendResult<>(null, metadata)));
    }
}
