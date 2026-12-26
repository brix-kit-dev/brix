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
import java.util.HashMap;

import org.apache.kafka.clients.admin.Admin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.ProducerListener;

import io.infra.adapter.kafka.KafkaClientSettings;
import io.infra.adapter.kafka.KafkaEventBroker;
import io.infra.adapter.kafka.KafkaEventTopics;

/**
 * The adapter's Kafka clients, in one place and closed with the host: the brokers, TLS and client identity they all
 * start from, the producer and the template that sends with it, and the admin client behind the broker view. None of
 * them is a bean, so the container hands nobody a raw Kafka client (the event bus's row of root §4.7,
 * BRX-RS-MANIFEST-029; convergence list point 45p-1). The relay's transport, the subscriptions' transport and the
 * health check are made from them.
 *
 * <p>Spring calls none of its callbacks on what is not a bean, so this class makes the ones an operator sees the
 * effect of: the producer's client id starts with {@code spring.application.name}, and the template times its sends
 * in the host's meter registry, as {@code spring.kafka.template} named {@code kafkaTemplate}, until the host closes.
 * </p>
 *
 * @author Brix Platform Authors
 * @since 3.2.0
 */
final class KafkaClients implements SmartInitializingSingleton, AutoCloseable {

    /**
     * How long the producer has to get rid of its records when the host stops. Whoever sent them no longer waits by then:
     * the relay sends again what Kafka did not confirm, and the queue has counted its BEST_EFFORT events as dropped.
     */
    private static final int CLOSES_WITHIN_SECONDS = 5;

    private static final Logger log = LoggerFactory.getLogger(KafkaClients.class);

    private final KafkaClientSettings settings;
    private final KafkaEventTopics topics;
    private final KafkaEventBroker broker;
    private final DefaultKafkaProducerFactory<String, String> producers;
    private final KafkaTemplate<String, String> template;

    KafkaClients(KafkaEventBusProperties properties, Environment environment, ApplicationContext context) {
        this.settings = KafkaClientSettings.of(properties.getBootstrapServers(), properties.getClient(),
            KafkaAutoConfiguration.eventSettings(properties), environment.matchesProfiles("prod", "production"));
        this.topics = new KafkaEventTopics(properties.getTopicPrefix());
        this.producers = new DefaultKafkaProducerFactory<>(
            KafkaAutoConfiguration.producerConfigs(properties, settings));
        // From the context the factory takes the application's name, for the client id.
        producers.setApplicationContext(context);
        producers.setBeanName("kafkaProducerFactory");
        producers.setPhysicalCloseTimeout(CLOSES_WITHIN_SECONDS);
        this.template = new KafkaTemplate<>(producers);
        // From the context the template takes the meter registry; the bean name is its timer's name.
        template.setApplicationContext(context);
        template.setBeanName("kafkaTemplate");
        // Spring's own listener logs an error for every record that fails, and the queue of the BEST_EFFORT events can
        // have a thousand under way. Whoever sends logs its failures: the transport the relay's, the queue one of its
        // own every ten seconds, the consumer those of the records it parks.
        template.setProducerListener(new ProducerListener<>() {
        });
        this.broker = new KafkaEventBroker(Admin.create(settings.configs()), topics,
            KafkaAutoConfiguration.eventSettings(properties), settings.production(), Clock.systemUTC());
        // A profile's name that is misspelt asks for nothing, and nothing else would say so.
        log.info("event=kafka.clients_made production_requirements={}", settings.production());
    }

    /** The template finds the host's meter registry and registers its timer. */
    @Override
    public void afterSingletonsInstantiated() {
        template.afterSingletonsInstantiated();
    }

    KafkaClientSettings settings() {
        return settings;
    }

    KafkaEventTopics topics() {
        return topics;
    }

    KafkaEventBroker broker() {
        return broker;
    }

    KafkaTemplate<String, String> template() {
        return template;
    }

    /**
     * Returns what the health check asks the brokers with: an admin client of these settings for each check.
     *
     * @return the admin of the health check
     */
    KafkaAdmin healthAdmin() {
        return new KafkaAdmin(new HashMap<>(settings.configs()));
    }

    /**
     * Closes the producer, takes the template's timers out of the meter registry and closes the broker view's admin
     * client, after Spring closed the beans made from them. The producer goes before the timers: a send that fails
     * while it closes would register a timer again.
     */
    @Override
    public void close() {
        try {
            producers.destroy();
        } finally {
            try {
                template.destroy();
            } finally {
                broker.close();
            }
        }
    }
}
