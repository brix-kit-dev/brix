/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.infra.adapter.kafka.config;

import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.json.JsonMapper;

import io.infra.adapter.kafka.CanonicalKafkaOutboxTransport;
import io.infra.adapter.kafka.KafkaClientSettings;
import io.infra.adapter.kafka.KafkaEventSettings;
import io.infra.adapter.kafka.KafkaEventSubscriptionTransport;
import io.infra.adapter.kafka.health.KafkaHealthIndicator;
import io.runtime.orchestrator.event.EventSubscriptionTransport;
import io.runtime.orchestrator.outbox.OutboxTransport;

/**
 * Kafka Event Bus Auto-Configuration.
 * 
 * <p>Spring Boot auto-configuration class of the canonical event bus on Kafka. Takes effect automatically when Kafka
 * dependencies exist in classpath and Kafka connection info is configured.</p>
 *
 * <p>For the host its beans are the relay's transport, the subscriptions' transport and the health check. The Kafka
 * clients they use are no beans: one more bean, internal to this package, owns them and closes them with the host
 * (convergence list point 45p-1).</p>
 * 
 * <h3>Configuration Items</h3>
 * <table border="1">
 *   <tr><th>Configuration</th><th>Description</th><th>Default</th></tr>
 *   <tr><td>brix.infra.kafka.enabled</td><td>Whether to enable</td><td>true</td></tr>
 *   <tr><td>brix.infra.kafka.bootstrap-servers</td><td>Kafka address</td><td>localhost:9092</td></tr>
 *   <tr><td>brix.infra.kafka.topic-prefix</td><td>Topic prefix</td><td></td></tr>
 *   <tr><td>brix.infra.kafka.client.*</td><td>TLS and client identity passed to every client:
 *       security.protocol, ssl.*, sasl.*</td><td></td></tr>
 *   <tr><td>brix.infra.kafka.events.partitions</td><td>Partitions of each event and command topic; at least 12
 *       under the production profile, which also refuses an existing topic with fewer</td><td>3</td></tr>
 *   <tr><td>brix.infra.kafka.events.replication-factor</td><td>Replicas of each topic; at least 3 under the
 *       production profile</td><td>1</td></tr>
 *   <tr><td>brix.infra.kafka.events.min-insync-replicas</td><td>Replicas that must have each write; at least 2 under
 *       the production profile</td><td>1</td></tr>
 * </table>
 * 
 * <h3>Conditional Assembly</h3>
 * <ul>
 *   <li>Requires KafkaTemplate class to be present (spring-kafka dependency)</li>
 *   <li>Configured brix.infra.kafka.enabled=true (default)</li>
 * </ul>
 * 
 * @author Brix Platform Authors Platform Team
 * @since 3.0.0
 */
@AutoConfiguration
@ConditionalOnClass(KafkaTemplate.class)
@ConditionalOnProperty(name = "brix.infra.kafka.enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(KafkaEventBusProperties.class)
@EnableScheduling
public class KafkaAutoConfiguration {

    /**
     * The settings of the adapter's producer: the brokers, TLS and client identity, string keys and values, the
     * reliability and performance settings of the properties, and the delivery timeouts.
     *
     * @param properties Kafka configuration properties
     * @param client the brokers, TLS and client identity
     * @return the producer settings
     */
    static Map<String, Object> producerConfigs(KafkaEventBusProperties properties, KafkaClientSettings client) {
        // Kafka connection, TLS and client identity
        Map<String, Object> configs = new HashMap<>(client.configs());
        
        // Serialization configuration
        configs.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        configs.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        
        // Reliability configuration (read from config properties)
        KafkaEventBusProperties.ProducerProperties producer = properties.getProducer();
        configs.put(ProducerConfig.ACKS_CONFIG, producer.getAcks());
        configs.put(ProducerConfig.RETRIES_CONFIG, producer.getRetries());
        configs.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);  // Idempotent producer
        
        // Performance configuration (read from config properties)
        configs.put(ProducerConfig.BATCH_SIZE_CONFIG, producer.getBatchSize());
        configs.put(ProducerConfig.LINGER_MS_CONFIG, producer.getLingerMs());
        configs.put(ProducerConfig.BUFFER_MEMORY_CONFIG, producer.getBufferMemory());
        configs.putAll(deliveryTimeouts(properties.getOutbox().getPublishTimeoutMs(), producer.getLingerMs()));
        return configs;
    }

    /**
     * The producer gives up on a record within the publish timeout: {@code delivery.timeout.ms} is the
     * timeout, a request waits at most what is left of it after the linger, and {@code send()} blocks for
     * metadata at most that long. The relay waits a little longer than the timeout, so a record it records
     * as failed is not still being sent (Kafka design D21).
     *
     * @param publishTimeoutMs the outbox publish timeout
     * @param lingerMs the producer linger
     * @return the producer settings
     */
    static Map<String, Object> deliveryTimeouts(long publishTimeoutMs, int lingerMs) {
        if (publishTimeoutMs <= lingerMs + 1000L) {
            throw new IllegalStateException("brix.infra.kafka.outbox.publish-timeout-ms must exceed the linger by"
                + " more than one second");
        }
        int deliveryTimeout = (int) Math.min(Integer.MAX_VALUE, publishTimeoutMs);
        int requestTimeout = Math.min(30000, deliveryTimeout - lingerMs);
        Map<String, Object> configs = new HashMap<>();
        configs.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, deliveryTimeout);
        configs.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, requestTimeout);
        configs.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, (long) deliveryTimeout);
        return configs;
    }

    /**
     * The adapter's Kafka clients, for the beans of this class only. Under the production profile ({@code prod} or
     * {@code production}) a configuration without TLS and a client certificate, or with fewer than three replicas or
     * two in-sync replicas per topic, or fewer than twelve partitions per event and command topic, stops the host
     * (Kafka design D35, §14 K24; standard-link plan point 5).
     *
     * @param properties Kafka configuration properties
     * @param environment the active profiles
     * @param context the host: its name starts the producer's client id, its meter registry times the sends
     * @return the clients; they close with the host
     */
    @Bean
    KafkaClients kafkaClients(KafkaEventBusProperties properties, Environment environment, ApplicationContext context) {
        return new KafkaClients(properties, environment, context);
    }

    /**
     * Creates the mapper of the canonical envelope's own fields (internal use, not registered as Spring Bean).
     *
     * <p>Avoids conflicts with Spring Boot auto-configured global ObjectMapper.
     * Each adapter module uses an independent ObjectMapper instance. The payload inside the envelope is the
     * platform's payload codec's ({@code MessagePayloads}), written and read with every digit of its decimals
     * (standard-link plan D236).</p>
     *
     * @return ObjectMapper instance
     */
    private static ObjectMapper createEventObjectMapper() {
        return JsonMapper.builder()
                // Keep the Jackson 2 defaults the event wire format was built on
                // (Java time types are supported natively by Jackson 3)
                .configureForJackson2()
                // Serialize datetime in ISO-8601 format
                .disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS)
                // Ignore unknown properties (compatibility)
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
                .build();
    }

    /**
     * Configures the canonical Outbox transport used by the L2B Relay. Kafka is the transport of every host and the
     * default of {@code brix.outbox.relay.transport} (standard-link plan D250), so the bean exists unless the
     * property names another transport, as an automated test does for the in-process test double.
     *
     * @param clients the adapter's Kafka clients: the template, the topic names and the broker view
     * @param properties Kafka configuration properties
     * @return canonical outbox transport
     */
    @Bean
    @ConditionalOnMissingBean(OutboxTransport.class)
    @ConditionalOnProperty(prefix = "brix.outbox.relay", name = "transport", havingValue = "kafka", matchIfMissing = true)
    OutboxTransport kafkaOutboxTransport(KafkaClients clients, KafkaEventBusProperties properties) {
        return new CanonicalKafkaOutboxTransport(
            clients.template(),
            clients.topics(),
            clients.broker(),
            createEventObjectMapper(),
            Duration.ofMillis(properties.getOutbox().getPublishTimeoutMs()));
    }

    /**
     * Consumes the declared subscriptions from Kafka for the runtime's subscription group, with the same switch as
     * the outbox transport: events sent to Kafka are always received from it (Kafka design §4.2, §4.3).
     *
     * @param clients the adapter's Kafka clients: the broker view, the topic names, the template that writes parking
     *     records and the settings the consumers start from
     * @param properties Kafka configuration properties
     * @return the subscription transport
     */
    @Bean
    @ConditionalOnMissingBean(EventSubscriptionTransport.class)
    @ConditionalOnProperty(prefix = "brix.outbox.relay", name = "transport", havingValue = "kafka", matchIfMissing = true)
    KafkaEventSubscriptionTransport kafkaEventSubscriptionTransport(
            KafkaClients clients, KafkaEventBusProperties properties) {
        return new KafkaEventSubscriptionTransport(clients.broker(), clients.topics(), eventSettings(properties),
            clients.settings().configs(), clients.template(), createEventObjectMapper(), Clock.systemUTC());
    }

    static KafkaEventSettings eventSettings(KafkaEventBusProperties properties) {
        KafkaEventBusProperties.EventsProperties events = properties.getEvents();
        return new KafkaEventSettings(events.getPartitions(), events.getReplicationFactor(),
            events.getMinInsyncReplicas(), events.getRetention(),
            events.getMaxPollRecords(), events.getPollTimeout(), events.getReadyCacheTtl(), events.getAdminTimeout(),
            events.getSendTimeout());
    }

    /**
     * Configures Kafka health indicator for Actuator.
     *
     * <p>Reports Kafka broker connectivity status at /actuator/health endpoint.</p>
     *
     * @param clients the adapter's Kafka clients, whose settings each check's admin client starts from
     * @param properties Kafka configuration properties
     * @return KafkaHealthIndicator instance
     */
    @Bean
    @ConditionalOnMissingBean(KafkaHealthIndicator.class)
    KafkaHealthIndicator kafkaHealthIndicator(KafkaClients clients, KafkaEventBusProperties properties) {
        return new KafkaHealthIndicator(clients.healthAdmin(), properties.getHealth().getTimeoutSeconds());
    }

}
