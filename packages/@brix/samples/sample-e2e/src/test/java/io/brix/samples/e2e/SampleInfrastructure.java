/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.samples.e2e;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.fail;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.Principal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.GroupListing;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.springframework.boot.actuate.endpoint.SecurityContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.EmbeddedKafkaKraftBroker;
import org.springframework.test.context.DynamicPropertyRegistry;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import io.runtime.orchestrator.outbox.MessageOperators;

/**
 * What one end-to-end test class runs against: its own PostgreSQL schema in the throwaway database of
 * {@code BRIX_P0_POSTGRES_URL}, an embedded Kafka broker with its own topic prefix, and the HTTP calls of a member.
 * Nothing is shared between runs.
 *
 * <p>A test class registers it as an extension and has {@code @DirtiesContext}: the host then starts after it and Spring
 * closes the host before it stops. A host that ran on had its relays and consumers hold rows and tables while the schema
 * was dropped, which PostgreSQL ended now and then as a deadlock, and logged some two hundred errors a run (standard-link
 * plan item 9 of 22).</p>
 */
final class SampleInfrastructure implements BeforeAllCallback {

    static final Duration WAIT = Duration.ofSeconds(60);
    static final ObjectMapper JSON = JsonMapper.builder().build();

    private static final HttpClient HTTP = HttpClient.newHttpClient();

    private final String schema;
    private final String topics;
    private EmbeddedKafkaBroker kafka;

    SampleInfrastructure() {
        String run = Long.toHexString(System.nanoTime() & 0xffffffL);
        this.schema = "sample_e2e_" + run;
        this.topics = "sample-e2e-" + run + "-";
    }

    String schema() {
        return schema;
    }

    String topic(String name) {
        return topics + name;
    }

    @Override
    public void beforeAll(ExtensionContext test) throws SQLException {
        // JUnit closes what a class has stored when all its extensions are done with it, Spring's included.
        test.getStore(ExtensionContext.Namespace.create(SampleInfrastructure.class))
            .put(schema, (AutoCloseable) this::stop);
        start();
    }

    private void start() throws SQLException {
        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA " + schema);
        }
        kafka = new EmbeddedKafkaKraftBroker(1, 3).brokerProperties(Map.of(
            "auto.create.topics.enable", "false",
            "group.initial.rebalance.delay.ms", "0"));
        kafka.afterPropertiesSet();
    }

    private void stop() throws Exception {
        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            await("the host has closed its database connections (does the test class have @DirtiesContext?)",
                Duration.ofSeconds(10), () -> hostsConnections(statement) == 0);
            statement.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        } finally {
            if (kafka != null) {
                kafka.destroy();
            }
        }
    }

    /** Stops the broker for good, as an outage that the host lives through; the class ends without it. */
    void stopKafka() {
        kafka.destroy();
        kafka = null;
    }

    /** Where every consumer group stands, and where every topic ends. */
    Map<String, Object> positions() throws Exception {
        try (Admin admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBrokersAsString()))) {
            Map<String, Object> positions = new TreeMap<>();
            for (GroupListing group : admin.listGroups().all().get(WAIT.toSeconds(), TimeUnit.SECONDS)) {
                positions.put("group " + group.groupId(), admin.listConsumerGroupOffsets(group.groupId())
                    .partitionsToOffsetAndMetadata().get(WAIT.toSeconds(), TimeUnit.SECONDS));
            }
            Map<TopicPartition, OffsetSpec> ends = new HashMap<>();
            admin.describeTopics(admin.listTopics().names().get(WAIT.toSeconds(), TimeUnit.SECONDS)).allTopicNames()
                .get(WAIT.toSeconds(), TimeUnit.SECONDS).forEach((topic, described) -> described.partitions()
                    .forEach(each -> ends.put(new TopicPartition(topic, each.partition()), OffsetSpec.latest())));
            admin.listOffsets(ends).all().get(WAIT.toSeconds(), TimeUnit.SECONDS)
                .forEach((partition, end) -> positions.put("end of " + partition, end.offset()));
            return positions;
        }
    }

    /** Whether so many records are parked by now, and every consumer group stands at the end of its topic. */
    boolean parkedAndAllElseFinished(long parked) {
        try {
            Map<String, Object> positions = positions();
            long parkedByNow = 0;
            for (Map.Entry<String, Object> each : positions.entrySet()) {
                if (each.getKey().startsWith("end of " + topic("brix.parked."))) {
                    parkedByNow += (Long) each.getValue();
                }
                if (each.getValue() instanceof Map<?, ?> group && !group.entrySet().stream().allMatch(stands ->
                        stands.getValue() instanceof OffsetAndMetadata at
                            && positions.get("end of " + stands.getKey()).equals(at.offset()))) {
                    return false;
                }
            }
            return parkedByNow == parked;
        } catch (Exception notTold) {
            throw new IllegalStateException(notTold);
        }
    }

    private int hostsConnections(Statement statement) {
        try (ResultSet connections = statement.executeQuery(
                "SELECT count(*) FROM pg_stat_activity WHERE application_name = '" + schema + "'")) {
            connections.next();
            return connections.getInt(1);
        } catch (SQLException failure) {
            throw new IllegalStateException(failure);
        }
    }

    void register(DynamicPropertyRegistry registry) {
        String url = System.getenv("BRIX_P0_POSTGRES_URL");
        registry.add("spring.datasource.url", () -> url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema
            + "&ApplicationName=" + schema);
        registry.add("spring.datasource.username", () -> System.getenv("BRIX_P0_POSTGRES_USER"));
        registry.add("spring.datasource.password", () -> System.getenv("BRIX_P0_POSTGRES_PASSWORD"));
        registry.add("brix.infra.kafka.bootstrap-servers", () -> kafka.getBrokersAsString());
        registry.add("brix.infra.kafka.topic-prefix", () -> topics);
    }

    static HttpResponse<String> post(int port, String path, Map<String, Object> body) throws Exception {
        return HTTP.send(request(port, path, body).build(), HttpResponse.BodyHandlers.ofString());
    }

    /** Sends a request with a key, as a client of an endpoint that replays its results does. */
    static HttpResponse<String> post(int port, String path, Map<String, Object> body, String idempotencyKey)
            throws Exception {
        return HTTP.send(request(port, path, body).header("Idempotency-Key", idempotencyKey).build(),
            HttpResponse.BodyHandlers.ofString());
    }

    /** Sends a request from nobody signed in, without a key. */
    static HttpResponse<String> postAnonymously(int port, String path, Map<String, Object> body) throws Exception {
        return HTTP.send(request(port, path, body).header(SampleHost.ANONYMOUS_HEADER, "yes").build(),
            HttpResponse.BodyHandlers.ofString());
    }

    /** Sends a request from nobody signed in, with a key. */
    static HttpResponse<String> postAnonymously(int port, String path, Map<String, Object> body,
            String idempotencyKey) throws Exception {
        return HTTP.send(request(port, path, body).header(SampleHost.ANONYMOUS_HEADER, "yes")
            .header("Idempotency-Key", idempotencyKey).build(), HttpResponse.BodyHandlers.ofString());
    }

    /**
     * Checks a call the runtime refused before it looked at the request (root BRX-RS-MANIFEST-022, 3.4.0): its status
     * and code, and nothing about what the request breaks.
     */
    static void assertRefusedBeforeTheRequest(HttpResponse<String> answer, int status, String code) {
        assertEquals(status, answer.statusCode(), answer.body());
        JsonNode body = JSON.readTree(answer.body());
        assertEquals(code, body.get("errorCode").asString(), answer.body());
        assertFalse(body.has("violations"), answer.body());
    }

    /** Sends a request as a platform operator, without a key. */
    static HttpResponse<String> postAsOperator(int port, String path, Map<String, Object> body) throws Exception {
        return HTTP.send(request(port, path, body).header(SampleHost.OPERATOR_HEADER, "9001").build(),
            HttpResponse.BodyHandlers.ofString());
    }

    /** Sends a request as a platform operator, with a key. */
    static HttpResponse<String> postAsOperator(int port, String path, Map<String, Object> body, String idempotencyKey)
            throws Exception {
        return HTTP.send(request(port, path, body).header(SampleHost.OPERATOR_HEADER, "9001")
            .header("Idempotency-Key", idempotencyKey).build(), HttpResponse.BodyHandlers.ofString());
    }

    /**
     * Sends a body as the text a client wrote, with its content type, as a platform operator with a key: numbers stay as
     * written, which a map would turn into Java numbers first.
     */
    static HttpResponse<String> postTextAsOperator(int port, String path, String contentType, String text,
            String idempotencyKey) throws Exception {
        return postText(port, path, contentType, text, idempotencyKey, SampleHost.OPERATOR_HEADER, "9001");
    }

    /** Sends a body as the text a client wrote, with its content type and a key, from nobody signed in. */
    static HttpResponse<String> postTextAnonymously(int port, String path, String contentType, String text,
            String idempotencyKey) throws Exception {
        return postText(port, path, contentType, text, idempotencyKey, SampleHost.ANONYMOUS_HEADER, "yes");
    }

    /** Sends a body as the text a client wrote, with its content type and a key, as the member. */
    static HttpResponse<String> postTextAsMember(int port, String path, String contentType, String text,
            String idempotencyKey) throws Exception {
        return postText(port, path, contentType, text, idempotencyKey, null, null);
    }

    private static HttpResponse<String> postText(int port, String path, String contentType, String text,
            String idempotencyKey, String who, String value) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .header("Content-Type", contentType)
            .header("Idempotency-Key", idempotencyKey)
            .timeout(Duration.ofSeconds(30))
            .POST(HttpRequest.BodyPublishers.ofString(text));
        if (who != null) {
            request.header(who, value);
        }
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** Sends a body as a publisher gives it, with its length or without one, and the headers given. */
    static HttpResponse<String> post(int port, String path, HttpRequest.BodyPublisher body, String... headers)
            throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).headers(headers)
            .timeout(Duration.ofSeconds(30)).POST(body).build(), HttpResponse.BodyHandlers.ofString());
    }

    /** Places an order under a key of its own: sample-orders' endpoint requires one (standard-link plan point 10a). */
    static HttpResponse<String> place(int port, Map<String, Object> order) throws Exception {
        return post(port, "/api/sample-orders/orders", order, UUID.randomUUID().toString());
    }

    private static HttpRequest.Builder request(int port, String path, Map<String, Object> body) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .header("Content-Type", "application/json")
            .timeout(Duration.ofSeconds(30))
            .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
    }

    static HttpResponse<String> get(int port, String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .timeout(Duration.ofSeconds(30))
            .GET()
            .build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }

    static HttpResponse<String> delete(int port, String path, String... headers) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .timeout(Duration.ofSeconds(30))
            .DELETE();
        if (headers.length > 0) {
            request.headers(headers);
        }
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** Writes a record to one of this run's topics, as a program other than the platform does. */
    void send(String topic, String key, String value) throws Exception {
        send(topic, Map.of(key, value));
    }

    /** Writes a record for each key to one of this run's topics, in the order of the map. */
    void send(String topic, Map<String, String> values) throws Exception {
        Map<String, Object> configs = Map.of(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBrokersAsString());
        try (KafkaProducer<String, String> producer =
                new KafkaProducer<>(configs, new StringSerializer(), new StringSerializer())) {
            for (Map.Entry<String, String> each : values.entrySet()) {
                producer.send(new ProducerRecord<>(topic, each.getKey(), each.getValue()))
                    .get(WAIT.toSeconds(), TimeUnit.SECONDS);
            }
        }
    }

    /**
     * Waits until each partition of a topic takes records. The host has just created it, and a busy broker needs seconds
     * until a partition is ready, although its metadata names a leader at once. A BEST_EFFORT event has about one second,
     * and is then given up, as promised.
     */
    void awaitWritable(String topic) throws InterruptedException {
        try (Admin admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBrokersAsString()))) {
            await("each partition of " + topic + " takes records", () -> {
                try {
                    Map<TopicPartition, OffsetSpec> ends = new HashMap<>();
                    admin.describeTopics(List.of(topic)).allTopicNames().get(10, TimeUnit.SECONDS).get(topic).partitions()
                        .forEach(each -> ends.put(new TopicPartition(topic, each.partition()), OffsetSpec.latest()));
                    admin.listOffsets(ends).all().get(10, TimeUnit.SECONDS);
                    return true;
                } catch (ExecutionException | TimeoutException notYet) {
                    return false;
                } catch (InterruptedException interrupted) {
                    throw new IllegalStateException(interrupted);
                }
            });
        }
    }

    List<String> read(String topic) {
        Map<String, Object> configs = new HashMap<>();
        configs.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBrokersAsString());
        configs.put(ConsumerConfig.GROUP_ID_CONFIG, "sample-e2e-reader-" + UUID.randomUUID());
        configs.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        configs.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        configs.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        List<String> values = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(configs)) {
            consumer.subscribe(List.of(topic));
            long deadline = System.nanoTime() + WAIT.toNanos();
            while (values.isEmpty() && System.nanoTime() < deadline) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(500))) {
                    values.add(record.value());
                }
            }
            // Anything else sent with it arrives in the same polls.
            for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofSeconds(1))) {
                values.add(record.value());
            }
        }
        return values;
    }

    static int count(JdbcTemplate jdbc, String sql, Object... arguments) {
        Integer count = jdbc.queryForObject(sql, Integer.class, arguments);
        return count == null ? 0 : count;
    }

    static void await(String what, BooleanSupplier condition) throws InterruptedException {
        await(what, WAIT, condition);
    }

    static void await(String what, Duration within, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + within.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                fail("timed out waiting until " + what);
            }
            Thread.sleep(100);
        }
    }

    /**
     * Opens a connection of its own to this run's schema, outside the host's pool, as another application's
     * transaction does.
     */
    Connection connection() throws SQLException {
        Connection connection = connect();
        try (Statement statement = connection.createStatement()) {
            statement.execute("SET search_path TO " + schema);
        }
        return connection;
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(System.getenv("BRIX_P0_POSTGRES_URL"),
            System.getenv("BRIX_P0_POSTGRES_USER"), System.getenv("BRIX_P0_POSTGRES_PASSWORD"));
    }

    /** What the management port says of an operator who used their key (standard-link plan §11.1, item 3 of the 22). */
    static SecurityContext operator(String name) {
        return new SecurityContext() {
            @Override
            public Principal getPrincipal() {
                return () -> name;
            }

            @Override
            public boolean isUserInRole(String role) {
                return MessageOperators.ROLE.equals(role);
            }
        };
    }
}
