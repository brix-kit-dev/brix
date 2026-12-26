/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.samples.e2e;

import static io.brix.samples.e2e.SampleInfrastructure.JSON;
import static io.brix.samples.e2e.SampleInfrastructure.WAIT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.sql.DataSource;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import io.runtime.orchestrator.bootstrap.RuntimeShellBootstrap;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

/**
 * A platform operator's endpoint, end to end on PostgreSQL (idempotency design §5.6, D78 to D85; root
 * BRX-RS-HOST-014, HOST-019, HOST-020, MANIFEST-018): the runtime holds it to its schemas and its declared status as it
 * does a plugin's endpoint, and the write happens in sample-orders' own unit of work, in the tenant the command names.
 * The key goes with that write, so a repeated call changes nothing, and a call that stopped after the owner committed
 * goes on from there. What the contract changes it announces through sample-orders' own outbox, with the write
 * (standard-link plan queue item 8, D125), and sample-shipping's shipment follows it.
 */
@SpringBootTest(classes = {SampleHost.class, SampleOperationalEndpointEndToEndTest.FormReader.class},
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "spring.jpa.open-in-view=false",
    "brix.capability.required[0]=io.runtime.sdk.capability.IdGeneratorCapability",
    "brix.runtime-shell.required-plugins[0]=sample-orders",
    "brix.runtime-shell.required-plugins[1]=sample-shipping",
    "brix.runtime-shell.required-operational-modules[0]=sample-operations",
    "brix.outbox.relay.enabled=true",
    "brix.outbox.relay.persistence.enabled=true",
    "brix.outbox.relay.owner=sample-e2e",
    "brix.outbox.relay.transport=kafka",
    "brix.outbox.relay.poll-delay=100ms",
    "brix.outbox.relay.retry-backoff-base=200ms",
    "brix.outbox.relay.retry-jitter-max=50ms",
    "brix.infra.kafka.outbox.publish-timeout-ms=3000",
    "brix.query.max-deadline=5s",
    "brix.tasks.min-interval=1s",
    "brix.runtime-shell.request-body-timeout=2s",
    "spring.servlet.multipart.enabled=true",
    "spring.servlet.multipart.max-file-size=1KB"
})
@EnabledIfEnvironmentVariable(named = "BRIX_P0_POSTGRES_URL", matches = ".+",
    disabledReason = "needs a throwaway PostgreSQL in BRIX_P0_POSTGRES_URL, _USER and _PASSWORD")
class SampleOperationalEndpointEndToEndTest {

    private static final SampleInfrastructure INFRASTRUCTURE = new SampleInfrastructure();
    private static final AtomicBoolean STARTED = new AtomicBoolean();
    private static final String ENTRY = "sample-operations/sample-operations.adjust-quantity.v1";
    private static final String ADJUSTED = "SampleOrderQuantityAdjusted";

    @LocalServerPort
    private int port;

    @Autowired
    private RuntimeShellBootstrap runtime;

    @Autowired
    private DataSource dataSource;

    @BeforeAll
    static void startInfrastructure() throws SQLException {
        INFRASTRUCTURE.start();
    }

    @AfterAll
    static void stopInfrastructure() throws SQLException {
        INFRASTRUCTURE.stop();
    }

    @DynamicPropertySource
    static void connections(DynamicPropertyRegistry registry) {
        INFRASTRUCTURE.register(registry);
    }

    @BeforeEach
    void ready() throws Exception {
        // The cases share the host, which starts once.
        if (STARTED.compareAndSet(false, true)) {
            runtime.start().readyFuture().toCompletableFuture().get(WAIT.toSeconds(), TimeUnit.SECONDS);
        }
        SampleOperationsModule.FAIL_AFTER_THE_WRITE.set(false);
    }

    @Test
    void anOperatorChangesAnOrderThroughTheOwnersContract() throws Exception {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        String orderId = placedOrder();

        // The declared status, and a response the runtime checked against its schema.
        HttpResponse<String> adjusted = adjust(SampleHost.TENANT, orderId, Map.of("delta", 2), key());
        assertEquals(201, adjusted.statusCode(), adjusted.body());
        JsonNode answer = JSON.readTree(adjusted.body());
        assertEquals(orderId, answer.get("orderId").asString());
        assertEquals(5, answer.get("quantity").asInt());
        assertEquals(2, answer.get("version").asInt());
        assertEquals(5, quantity(jdbc, orderId));

        // A request the schema refuses never reaches the handler.
        HttpResponse<String> invalid = adjust(SampleHost.TENANT, orderId, Map.of("delta", "two"), key());
        assertEquals(400, invalid.statusCode(), invalid.body());
        assertEquals("endpoint.invalid_request", JSON.readTree(invalid.body()).get("errorCode").asString());
        HttpResponse<String> nothing = adjust(SampleHost.TENANT, orderId, Map.of(), key());
        assertEquals(400, nothing.statusCode(), nothing.body());
        // Root BRX-RS-MANIFEST-022 (3.4.0): the caller is checked before the request. Nobody signed in gets 401, and a
        // member's token, which is not a platform token, 403, whatever the request; neither is told what it breaks.
        SampleInfrastructure.assertRefusedBeforeTheRequest(SampleInfrastructure.postAnonymously(port,
            path(SampleHost.TENANT, orderId), Map.of("delta", "two"), key()), 401, "endpoint.authentication_required");
        SampleInfrastructure.assertRefusedBeforeTheRequest(SampleInfrastructure.post(port,
            path(SampleHost.TENANT, orderId), Map.of("delta", "two"), key()), 403, "endpoint.token_not_accepted");

        // The owner's refusal rolls its unit of work back, and the operator gets the module's code for it, whose
        // category gives the status (standard-link plan queue item 39, 39f).
        HttpResponse<String> tooMany = adjust(SampleHost.TENANT, orderId, Map.of("delta", 5000), key());
        assertEquals(409, tooMany.statusCode(), tooMany.body());
        assertEquals("sample-operations.order_quantity_invalid",
            JSON.readTree(tooMany.body()).get("errorCode").asString());

        // The unit of work is bound to the tenant the command names: another tenant does not see the order.
        HttpResponse<String> elsewhere = adjust(SampleHost.TENANT + 1, orderId, Map.of("delta", 1), key());
        assertEquals(404, elsewhere.statusCode(), elsewhere.body());
        assertEquals("sample-operations.order_not_found", JSON.readTree(elsewhere.body()).get("errorCode").asString());

        // A member's token is not a platform token.
        HttpResponse<String> member = SampleInfrastructure.post(port, path(SampleHost.TENANT, orderId), Map.of("delta", 1),
            key());
        assertEquals(403, member.statusCode(), member.body());

        assertEquals(5, quantity(jdbc, orderId));
    }

    @Test
    void theShipmentFollowsTheChangeThroughTheOwnersOutbox() throws Exception {
        // Standard-link plan queue item 8, D125.
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        String orderId = placedOrder();
        SampleInfrastructure.await("sample-shipping prepared the shipment", () -> shipped(jdbc, orderId, 3, 1));

        HttpResponse<String> adjusted = adjust(SampleHost.TENANT, orderId, Map.of("delta", 2), key());
        assertEquals(201, adjusted.statusCode(), adjusted.body());

        // The contract's event went into sample-orders' outbox with the change, in the order's tenant, and the relay
        // published it.
        assertEquals(1, adjustments(jdbc, orderId));
        SampleInfrastructure.await("the relay published SampleOrderQuantityAdjusted", () -> "PUBLISHED".equals(
            jdbc.queryForObject("SELECT status FROM sample_orders_outbox WHERE message_type = ? AND partition_key = ?",
                String.class, ADJUSTED, "order." + orderId)));
        Map<String, Object> outbox = jdbc.queryForMap("SELECT event_id, tenant_id, scope, reliability,"
            + " producer_plugin_id FROM sample_orders_outbox WHERE message_type = ? AND partition_key = ?", ADJUSTED,
            "order." + orderId);
        assertEquals(SampleHost.TENANT, ((Number) outbox.get("tenant_id")).longValue());
        assertEquals("TENANT", outbox.get("scope"));
        assertEquals("STANDARD", outbox.get("reliability"));
        assertEquals("sample-orders", outbox.get("producer_plugin_id"));

        // sample-shipping's shipment followed it, and its inbox recorded the event.
        SampleInfrastructure.await("the shipment follows the change", () -> shipped(jdbc, orderId, 5, 2));
        assertEquals(1, count(jdbc, "SELECT COUNT(*) FROM sample_shipping_inbox WHERE handler_id = ? AND message_id = ?"
            + " AND status = 'PROCESSED'", "sample-shipping.follow-quantity.v1", outbox.get("event_id")));

        // A change the owner refuses rolls back with its unit of work, event and all; the shipment stays.
        HttpResponse<String> tooMany = adjust(SampleHost.TENANT, orderId, Map.of("delta", 5000), key());
        assertEquals(409, tooMany.statusCode(), tooMany.body());
        assertEquals(1, adjustments(jdbc, orderId));
        assertTrue(shipped(jdbc, orderId, 5, 2));
    }

    @Test
    void aChangeIsReadWithTheDigitsTheOperatorWrote() throws Exception {
        // Standard-link plan queue item 7, D123, D124.
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        String orderId = placedOrder();

        // Queue item 10, Q10b (D131): a body that is not JSON text is an invalid request, in the runtime's own envelope,
        // one violation for the whole body.
        HttpResponse<String> notJson = adjustText(orderId, "application/json", "{\"delta\": ");
        assertEquals(400, notJson.statusCode(), notJson.body());
        assertViolation(notJson, "$", "json");
        // D132: a body of another content type is answered 415 as before; YAML, which the host's YAML module used to
        // read, too (D130).
        assertEquals(415, adjustText(orderId, "text/plain", "{\"delta\": 1}").statusCode());
        assertEquals(415, adjustText(orderId, "application/yaml", "delta: 1\n").statusCode());
        // Root BRX-RS-MANIFEST-022: nobody signed in gets 401 and a member's token 403, whatever the body.
        String path = path(SampleHost.TENANT, orderId);
        for (String[] body : new String[][] {{"application/json", "{\"delta\": "}, {"text/plain", "x"},
                {"application/yaml", "delta: 1\n"}}) {
            SampleInfrastructure.assertRefusedBeforeTheRequest(SampleInfrastructure.postTextAnonymously(port, path,
                body[0], body[1], key()), 401, "endpoint.authentication_required");
            SampleInfrastructure.assertRefusedBeforeTheRequest(SampleInfrastructure.postTextAsMember(port, path,
                body[0], body[1], key()), 403, "endpoint.token_not_accepted");
        }
        assertEquals(3, quantity(jdbc, orderId));
        // A whole number written with a fraction of zero is the whole number, as it was.
        HttpResponse<String> whole = adjustText(orderId, "application/json", "{\"delta\": 2.0}");
        assertEquals(201, whole.statusCode(), whole.body());
        assertEquals(5, quantity(jdbc, orderId));

        // 2 as a double, so the change used to be made.
        HttpResponse<String> notWhole = adjustText(orderId, "application/json", "{\"delta\": 2.0000000000000001}");
        assertEquals(400, notWhole.statusCode(), notWhole.body());
        assertViolation(notWhole, "/delta", "type");
        // Eleven characters, a billion digits written out: refused before anything works on it.
        HttpResponse<String> tooLong = adjustText(orderId, "application/json", "{\"delta\": 1e999999999}");
        assertEquals(400, tooLong.statusCode(), tooLong.body());
        assertViolation(tooLong, "/delta", "type");
        assertEquals(5, quantity(jdbc, orderId));
        // Only the change that was made is announced.
        assertEquals(1, adjustments(jdbc, orderId));
    }

    @Test
    void aQueryTheHostCannotReadIsRefusedAsABodyItCannotRead() throws Exception {
        // Standard-link plan §11.1, point 45i: Tomcat fails the first that asks for the parameters of such a request,
        // the runtime's controller, which answered 500.
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        String orderId = placedOrder();
        byte[] change = "{\"delta\": 1}".getBytes(StandardCharsets.UTF_8);
        String target = path(SampleHost.TENANT, orderId) + "?a=%zz";
        String lines = "Connection: close\r\nContent-Length: " + change.length + "\r\nIdempotency-Key: " + key()
            + "\r\n";

        Raw refused = call("POST", target, "application/json", lines + ANONYMOUS, change, change.length, Duration.ZERO);
        Raw invalid = call("POST", target, "application/json", lines + OPERATOR, change, change.length, Duration.ZERO);

        assertEquals(401, refused.status(), refused.toString());
        assertEquals(400, invalid.status(), invalid.toString());
        JsonNode body = JSON.readTree(invalid.body());
        assertEquals("endpoint.invalid_request", body.get("errorCode").asString(), invalid.toString());
        assertEquals("query", body.get("violations").get(0).get("rule").asString(), invalid.toString());
        assertEquals(3, quantity(jdbc, orderId));
    }

    @Test
    void aBodyLongerThanTheHostTakesIsRefused() throws Exception {
        // Standard-link plan §11.1, hardening item 6, D280: 1 MiB, as this host sets no other limit.
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        String orderId = placedOrder();
        String change = "{\"delta\": 1}";
        String longest = change + " ".repeat(1024 * 1024 - change.length());
        HttpResponse<String> taken = adjustText(orderId, "application/json", longest);
        assertEquals(201, taken.statusCode(), taken.body());

        String tooLong = longest + " ";
        assertTooLarge(adjustText(orderId, "application/json", tooLong));
        // A client need not say beforehand how long its body is.
        String path = path(SampleHost.TENANT, orderId);
        assertTooLarge(SampleInfrastructure.post(port, path, HttpRequest.BodyPublishers.ofInputStream(
                () -> new ByteArrayInputStream(tooLong.getBytes(StandardCharsets.UTF_8))),
            "Content-Type", "application/json", "Idempotency-Key", key(), SampleHost.OPERATOR_HEADER, "9001"));
        // Root BRX-RS-MANIFEST-022: the caller is checked before anything of the request, its length included.
        SampleInfrastructure.assertRefusedBeforeTheRequest(SampleInfrastructure.postTextAnonymously(port, path,
            "application/json", tooLong, key()), 401, "endpoint.authentication_required");
        SampleInfrastructure.assertRefusedBeforeTheRequest(SampleInfrastructure.postTextAsMember(port, path,
            "application/json", tooLong, key()), 403, "endpoint.token_not_accepted");

        assertEquals(4, quantity(jdbc, orderId));
        assertEquals(1, adjustments(jdbc, orderId));
    }

    @Test
    void aBodyThatComesTooSlowlyIsRefusedOnceTheHostHasWaitedForItAsLongAsItWaits() throws Exception {
        // Standard-link plan §11.1, point 2a, D281: this host waits 2 s for a body in all. The code before waited for
        // each of its bytes as long as for a new request, so a caller kept one of the host's request threads as long as
        // it liked; this one, a byte every 250 ms, would have been answered 201 after 10 s.
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        String orderId = placedOrder();

        Raw slow = slowCall(OPERATOR, orderId, padded("{\"delta\": 1}", 40), 40, Duration.ofMillis(250));

        assertEquals(408, slow.status(), slow.toString());
        assertEquals("endpoint.request_timeout", JSON.readTree(slow.body()).get("errorCode").asString(),
            slow.toString());
        assertTrue(slow.answeredMillis() < 6_000, slow.toString());
        assertTrue(slow.closedMillis() >= 0 && slow.closedMillis() < 8_000, slow.toString());
        assertEquals(3, quantity(jdbc, orderId));
        assertEquals(0, adjustments(jdbc, orderId));
    }

    @Test
    void aBodyThatStopsComingIsRefusedAsSoon() throws Exception {
        // Standard-link plan §11.1, point 2a, D281: the servlet container's own wait for the next bytes of a body is no
        // longer than the host's time; it was 60 s, as long as for a new request.
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        String orderId = placedOrder();

        Raw silent = slowCall(OPERATOR, orderId, padded("{\"delta\": 1}", 40), 5, Duration.ofMillis(10));

        // Tomcat answers it itself, through the host's error page.
        assertEquals(408, silent.status(), silent.toString());
        assertTrue(silent.answeredMillis() < 6_000, silent.toString());
        assertTrue(silent.closedMillis() >= 0 && silent.closedMillis() < 8_000, silent.toString());
        assertEquals(3, quantity(jdbc, orderId));
        assertEquals(0, adjustments(jdbc, orderId));
    }

    @Test
    void aCallRefusedBeforeItsBodyKeepsNoThreadForTheRestOfIt() throws Exception {
        // Standard-link plan §11.1, point 2a, D281: nobody signed in is answered 401 at once, and the host reads and
        // drops the rest of the body only while its time lasts; the answer ends after that. The code before read and
        // dropped up to 2 MiB of it, however slowly it came: this one, a byte every 250 ms, would have kept a request
        // thread for 100 s. A caller that sends all of its body before it reads the answer still gets to read it
        // (aBodyLongerThanTheHostTakesIsRefused).
        String orderId = placedOrder();

        Raw refused = slowCall(ANONYMOUS, orderId, padded("{\"delta\": 1}", 400), 400, Duration.ofMillis(250));

        assertEquals(401, refused.status(), refused.toString());
        assertEquals("endpoint.authentication_required", JSON.readTree(refused.body()).get("errorCode").asString(),
            refused.toString());
        assertTrue(refused.answeredMillis() < 3_000, refused.toString());
        assertTrue(refused.completeMillis() >= 0 && refused.completeMillis() < 4_000, refused.toString());
        assertTrue(refused.closedMillis() >= 0 && refused.closedMillis() < 6_000, refused.toString());
    }

    @Test
    void aBodyInChunksWhoseSizeLineGoesOnIsRefusedAtOnce() throws Exception {
        // Standard-link plan §11.1, point 2a, D281: Tomcat reads the size line of a chunk within one read, waiting for
        // each of its bytes, and the host counts the time of a read only once it is over. A line that went on, a byte
        // every 250 ms, kept the request's thread past the host's 2 s, as long as the caller liked: the host takes no
        // chunk extensions now.
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        String orderId = placedOrder();

        Raw endless = slowCall(OPERATOR, orderId, CHUNKED, ENDLESS_LINE, ENDLESS_LINE.length, Duration.ofMillis(250));

        // Tomcat answers it itself, through the host's error page.
        assertEquals(400, endless.status(), endless.toString());
        assertTrue(endless.answeredMillis() < 3_000, endless.toString());
        assertTrue(endless.closedMillis() >= 0 && endless.closedMillis() < 4_000, endless.toString());
        assertEquals(3, quantity(jdbc, orderId));
        assertEquals(0, adjustments(jdbc, orderId));
    }

    @Test
    void aCallRefusedBeforeItsBodyInChunksKeepsNoThreadForItEither() throws Exception {
        // Standard-link plan §11.1, point 2a, D281: what is left of a body in chunks is dropped in the same reads.
        String orderId = placedOrder();

        Raw refused = slowCall(ANONYMOUS, orderId, CHUNKED, ENDLESS_LINE, ENDLESS_LINE.length, Duration.ofMillis(250));

        assertEquals(401, refused.status(), refused.toString());
        assertTrue(refused.answeredMillis() < 3_000, refused.toString());
        assertTrue(refused.closedMillis() >= 0 && refused.closedMillis() < 4_000, refused.toString());
    }

    @Test
    void aBodyInChunksIsTakenAsAnyOther() throws Exception {
        // Without chunk extensions and trailer fields, the chunks and the line that ends them are taken as before.
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        String orderId = placedOrder();
        byte[] chunks = "6\r\n{\"delt\r\n6\r\na\": 1}\r\n0\r\n\r\n".getBytes(StandardCharsets.US_ASCII);

        Raw taken = slowCall(OPERATOR, orderId, CHUNKED + "\r\nConnection: close", chunks, chunks.length,
            Duration.ZERO);

        assertEquals(201, taken.status(), taken.toString());
        assertEquals(4, quantity(jdbc, orderId));
        assertEquals(1, adjustments(jdbc, orderId));
    }

    @Test
    void aFormOrAnUploadIsNotReadBeforeTheAccessChecks() throws Exception {
        // Standard-link plan §11.1, item 4 of the 22, D400: Spring's DispatcherServlet read every multipart body for
        // callers who need not have signed in. The bodies announced here never come: a host that reads one first
        // answers 408. This host takes uploads, for a controller of its own; SampleFormsAndUploadsTest has one that
        // does not, and the other methods, for which this sample has no endpoint.
        String orderId = placedOrder();
        for (String type : List.of("application/x-www-form-urlencoded", MULTIPART)) {
            assertEquals(401, statusFromTheHead(type, orderId), type);
        }

        // One from a caller who may call the endpoint is refused unread: the endpoints take JSON only.
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        byte[] parts = "--b\r\nContent-Disposition: form-data; name=\"a\"\r\n\r\nb\r\n--b--\r\n"
            .getBytes(StandardCharsets.US_ASCII);
        Raw refused = slowCall("POST", MULTIPART, OPERATOR, orderId,
            "Content-Length: " + parts.length + "\r\nConnection: close", parts, parts.length, Duration.ZERO);
        assertEquals(415, refused.status(), refused.toString());
        assertEquals(3, quantity(jdbc, orderId));
        assertEquals(0, adjustments(jdbc, orderId));
    }

    @Test
    void aFormThatAFilterReadsComesNoSlowerThanTheHostWaitsForIt() throws Exception {
        // Standard-link plan §11.1, point 2b, D282: Tomcat reads a form sent with POST itself as soon as anything asks
        // for a parameter, as a filter of the host's own may before any access check. The code before limited only each
        // wait for the next bytes, so a caller who need not have signed in kept a request thread as long as it liked:
        // this form, a byte every 250 ms, was read for 10 s and answered 200, and the host logged nothing.
        byte[] form = ("tenantId=42&pad=" + "x".repeat(24)).getBytes(StandardCharsets.US_ASCII);
        ListAppender<ILoggingEvent> logged = bodyTimeouts();

        Raw slow = call("POST", FORMS, "application/x-www-form-urlencoded", "Content-Length: " + form.length, form,
            form.length, Duration.ofMillis(250));

        // Tomcat ends the read as it does when its own wait for the next bytes ends: without an answer.
        assertEquals("", slow.text(), slow.toString());
        assertTrue(slow.closedMillis() >= 1_500 && slow.closedMillis() < 6_000, slow.toString());
        assertEquals(1, bodyTimeouts(logged, FORMS).size(), slow.toString());

        // A form that comes in time is read as before.
        Raw taken = call("POST", FORMS, "application/x-www-form-urlencoded",
            "Content-Length: " + form.length + "\r\nConnection: close", form, form.length, Duration.ZERO);
        assertEquals(200, taken.status(), taken.toString());
        assertEquals("42", taken.body(), taken.toString());
    }

    @Test
    void anUploadComesNoSlowerThanTheHostWaitsForItEither() throws Exception {
        // Standard-link plan §11.1, point 2b, D282: Tomcat reads an upload itself, when a controller asks for its parts
        // or a filter for a parameter, and limited only each wait for the next bytes. The file of this one, a byte
        // every 150 ms, would take 11 s. The headers of its part come at once: call() ends them like the request's.
        byte[] file = ("x".repeat(64) + "\r\n--b--\r\n").getBytes(StandardCharsets.US_ASCII);
        String part = "Content-Length: " + (PART.length() + 4 + file.length) + "\r\n\r\n" + PART;
        // Tomcat refuses the filter's itself; the controller's fails with the end of the wait.
        for (Map.Entry<String, Integer> target : Map.of(FORMS, 400, UPLOADS, 408).entrySet()) {
            ListAppender<ILoggingEvent> logged = bodyTimeouts();

            Raw slow = call("POST", target.getKey(), MULTIPART, part, file, file.length, Duration.ofMillis(150));

            assertEquals(target.getValue(), slow.status(), slow.toString());
            assertTrue(slow.answeredMillis() >= 1_500 && slow.answeredMillis() < 6_000, slow.toString());
            assertTrue(slow.closedMillis() >= 0 && slow.closedMillis() < 8_000, slow.toString());
            assertEquals(1, bodyTimeouts(logged, target.getKey()).size(), slow.toString());
        }

        // One that comes in time is taken, unless it is longer than the host's settings let it be.
        String closing = "\r\nConnection: close";
        byte[] upload = upload("abc");
        Raw taken = call("POST", UPLOADS, MULTIPART, "Content-Length: " + upload.length + closing, upload,
            upload.length, Duration.ZERO);
        assertEquals(200, taken.status(), taken.toString());
        assertEquals("3", taken.body(), taken.toString());
        byte[] large = upload("x".repeat(2048));
        Raw refused = call("POST", UPLOADS, MULTIPART, "Content-Length: " + large.length + closing, large, large.length,
            Duration.ZERO);
        assertEquals(413, refused.status(), refused.toString());
    }

    private static byte[] upload(String content) {
        return (PART + "\r\n\r\n" + content + "\r\n--b--\r\n").getBytes(StandardCharsets.US_ASCII);
    }

    @Test
    void aRepeatedChangeIsMadeOnce() throws Exception {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        String orderId = placedOrder();
        String key = key();
        HttpResponse<String> first = adjust(SampleHost.TENANT, orderId, Map.of("delta", 2), key);
        assertEquals(201, first.statusCode(), first.body());
        int handled = SampleOperationsModule.HANDLED.get();

        // The first answer again, before the handler: the owner writes nothing.
        HttpResponse<String> again = adjust(SampleHost.TENANT, orderId, Map.of("delta", 2), key);
        assertEquals(201, again.statusCode(), again.body());
        assertEquals("true", again.headers().firstValue("Idempotent-Replayed").orElse(null));
        assertEquals(JSON.readTree(first.body()), JSON.readTree(again.body()));
        assertEquals(handled, SampleOperationsModule.HANDLED.get());
        assertEquals(5, quantity(jdbc, orderId));

        // Other content under the key, and no key at all, are refused before the handler.
        HttpResponse<String> other = adjust(SampleHost.TENANT, orderId, Map.of("delta", 1), key);
        assertEquals(422, other.statusCode(), other.body());
        assertEquals("endpoint.idempotency_conflict", JSON.readTree(other.body()).get("errorCode").asString());
        HttpResponse<String> none = SampleInfrastructure.postAsOperator(port, path(SampleHost.TENANT, orderId),
            Map.of("delta", 1));
        assertEquals(400, none.statusCode(), none.body());
        assertEquals("endpoint.idempotency_key_required", JSON.readTree(none.body()).get("errorCode").asString());
        assertEquals(handled, SampleOperationsModule.HANDLED.get());
        assertEquals(5, quantity(jdbc, orderId));

        // The owner's table holds the record: the contract's result and the endpoint's answer, under the operator's scope.
        assertEquals(1, count(jdbc, "SELECT COUNT(*) FROM sample_orders_endpoint_idempotency WHERE entry_id = ?"
            + " AND idempotency_key = ? AND result_status = 201 AND idempotency_scope = 'platform|9001'"
            + " AND write_result ->> 'quantity' = '5' AND result_body ->> 'orderId' = ?", ENTRY, key, orderId));
        // The repeats announced nothing: the one event is the first call's.
        assertEquals(1, adjustments(jdbc, orderId));
    }

    @Test
    void aChangeThatStoppedAfterTheOwnerCommittedGoesOnFromThere() throws Exception {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        String orderId = placedOrder();
        String key = key();
        SampleOperationsModule.FAIL_AFTER_THE_WRITE.set(true);

        // The owner committed, then the handler failed: the change stands, with its result and no answer.
        HttpResponse<String> stopped = adjust(SampleHost.TENANT, orderId, Map.of("delta", 1), key);
        assertEquals(503, stopped.statusCode(), stopped.body());
        assertEquals("sample-operations.audit_write_failed", JSON.readTree(stopped.body()).get("errorCode").asString());
        assertEquals(4, quantity(jdbc, orderId));
        assertEquals(1, count(jdbc, "SELECT COUNT(*) FROM sample_orders_endpoint_idempotency WHERE idempotency_key = ?"
            + " AND result_status IS NULL AND write_result ->> 'quantity' = '4'", key));
        // Its event committed with it, so the shipment follows a change the operator has no answer for yet.
        assertEquals(1, adjustments(jdbc, orderId));
        SampleInfrastructure.await("the shipment follows the committed change", () -> shipped(jdbc, orderId, 4, 2));

        // Other content is still a conflict, before the handler.
        HttpResponse<String> other = adjust(SampleHost.TENANT, orderId, Map.of("delta", 2), key);
        assertEquals(422, other.statusCode(), other.body());

        // The handler runs again and the contract gives its result again; the owner writes nothing.
        SampleOperationsModule.FAIL_AFTER_THE_WRITE.set(false);
        int handled = SampleOperationsModule.HANDLED.get();
        HttpResponse<String> resumed = adjust(SampleHost.TENANT, orderId, Map.of("delta", 1), key);
        assertEquals(201, resumed.statusCode(), resumed.body());
        assertEquals("true", resumed.headers().firstValue("Idempotent-Replayed").orElse(null));
        assertEquals(4, JSON.readTree(resumed.body()).get("quantity").asInt());
        assertEquals(handled + 1, SampleOperationsModule.HANDLED.get());
        assertEquals(4, quantity(jdbc, orderId));

        // From now on the answer comes before the handler.
        HttpResponse<String> again = adjust(SampleHost.TENANT, orderId, Map.of("delta", 1), key);
        assertEquals("true", again.headers().firstValue("Idempotent-Replayed").orElse(null));
        assertEquals(JSON.readTree(resumed.body()), JSON.readTree(again.body()));
        assertEquals(handled + 1, SampleOperationsModule.HANDLED.get());
        // The contract's kept result came back without the contract running again, so nothing was announced twice.
        assertEquals(1, adjustments(jdbc, orderId));
    }

    @Test
    void aChangeTheOwnerRefusesLeavesItsKeyFree() throws Exception {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        String orderId = placedOrder();
        String key = key();

        HttpResponse<String> refused = adjust(SampleHost.TENANT, orderId, Map.of("delta", 5000), key);
        assertEquals(409, refused.statusCode(), refused.body());
        assertEquals(0, count(jdbc, "SELECT COUNT(*) FROM sample_orders_endpoint_idempotency WHERE idempotency_key = ?", key));
        assertEquals(0, adjustments(jdbc, orderId));

        // Nothing holds the key, so other content under it is a new call.
        HttpResponse<String> changed = adjust(SampleHost.TENANT, orderId, Map.of("delta", 1), key);
        assertEquals(201, changed.statusCode(), changed.body());
        assertEquals(4, quantity(jdbc, orderId));
        assertEquals(1, adjustments(jdbc, orderId));
    }

    @Test
    void aSecondCallWhileTheFirstRunsIsToldAtOnce() throws Exception {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        String orderId = placedOrder();
        String key = key();
        try (Connection holder = INFRASTRUCTURE.connection()) {
            holder.setAutoCommit(false);
            try (Statement statement = holder.createStatement()) {
                statement.execute("LOCK TABLE sample_orders_order IN ACCESS EXCLUSIVE MODE");
            }
            // The first call waits for the order table in the owner's transaction, holding the key.
            CompletableFuture<HttpResponse<String>> running = CompletableFuture.supplyAsync(() -> {
                try {
                    return adjust(SampleHost.TENANT, orderId, Map.of("delta", 1), key);
                } catch (Exception failed) {
                    throw new IllegalStateException(failed);
                }
            });
            SampleInfrastructure.await("the first call took its key", () -> count(jdbc,
                "SELECT COUNT(*) FROM pg_locks WHERE locktype = 'advisory' AND granted") == 1);
            long started = System.nanoTime();
            HttpResponse<String> whileRunning = adjust(SampleHost.TENANT, orderId, Map.of("delta", 1), key);
            assertEquals(409, whileRunning.statusCode(), whileRunning.body());
            assertEquals("endpoint.idempotency_in_progress", JSON.readTree(whileRunning.body()).get("errorCode").asString());
            assertTrue(Duration.ofNanos(System.nanoTime() - started).toSeconds() < 5, "it did not wait for the first");
            holder.rollback();
            assertEquals(201, running.get(30, TimeUnit.SECONDS).statusCode());
        }
        assertEquals(4, quantity(jdbc, orderId));
        assertEquals("true", adjust(SampleHost.TENANT, orderId, Map.of("delta", 1), key).headers()
            .firstValue("Idempotent-Replayed").orElse(null));
        assertEquals(4, quantity(jdbc, orderId));
    }

    /** Places an order of three items as the member, and returns its id. */
    private String placedOrder() throws Exception {
        HttpResponse<String> placed = SampleInfrastructure.place(port, Map.of("sku", "sku-1", "quantity", 3));
        assertEquals(201, placed.statusCode(), placed.body());
        return JSON.readTree(placed.body()).get("orderId").asString();
    }

    private HttpResponse<String> adjust(long tenantId, String orderId, Map<String, Object> body, String key)
            throws Exception {
        return SampleInfrastructure.postAsOperator(port, path(tenantId, orderId), body, key);
    }

    private HttpResponse<String> adjustText(String orderId, String contentType, String text) throws Exception {
        return SampleInfrastructure.postTextAsOperator(port, path(SampleHost.TENANT, orderId), contentType, text, key());
    }

    private static final String OPERATOR = SampleHost.OPERATOR_HEADER + ": 9001";
    private static final String ANONYMOUS = SampleHost.ANONYMOUS_HEADER + ": yes";
    private static final String CHUNKED = "Transfer-Encoding: chunked";
    private static final String MULTIPART = "multipart/form-data; boundary=b";
    /** The headers of an upload's only part, a file. */
    private static final String PART = "--b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"f\"";

    /** Where {@link FormReader} answers. */
    private static final String FORMS = "/sample-forms/tenant";

    /** Where {@link Uploads} answers. */
    private static final String UPLOADS = "/sample-uploads";

    /** The size line of a chunk that goes on, with an extension: 15 s of it, a byte every 250 ms. */
    private static final byte[] ENDLESS_LINE = ("1;" + "a".repeat(58)).getBytes(StandardCharsets.US_ASCII);

    /**
     * What a call over a socket of its own got, and when: its status, the text of the answer and its body, and the
     * milliseconds after the call began at which its first bytes came, all of it had come, and the host closed the
     * connection, or -1.
     */
    private record Raw(int status, String text, String body, long answeredMillis, long completeMillis,
            long closedMillis) {

        static Raw of(byte[] bytes, long answeredMillis, long completeMillis, long closedMillis) {
            String text = new String(bytes, StandardCharsets.UTF_8);
            int end = text.indexOf("\r\n\r\n");
            if (!text.startsWith("HTTP/1.1 ") || end < 0) {
                return new Raw(-1, text, "", answeredMillis, completeMillis, closedMillis);
            }
            String body = text.substring(end + 4);
            if (text.substring(0, end).toLowerCase(Locale.ROOT).contains("transfer-encoding: chunked")) {
                body = unchunked(body);
            }
            return new Raw(Integer.parseInt(text.substring(9, 12)), text, body, answeredMillis, completeMillis,
                closedMillis);
        }

        /** Whether the bytes hold a whole answer: its head and as much of its body as the head announces. */
        static boolean whole(byte[] bytes) {
            String text = new String(bytes, StandardCharsets.ISO_8859_1);
            int end = text.indexOf("\r\n\r\n");
            if (end < 0) {
                return false;
            }
            String head = text.substring(0, end).toLowerCase(Locale.ROOT);
            String body = text.substring(end + 4);
            if (head.contains("transfer-encoding: chunked")) {
                return body.startsWith("0\r\n\r\n") || body.contains("\r\n0\r\n\r\n");
            }
            int length = head.indexOf("content-length:");
            if (length < 0) {
                return false;
            }
            int line = head.indexOf("\r\n", length);
            return body.length() >= Long.parseLong(head.substring(length + 15, line < 0 ? head.length() : line).trim());
        }

        /** The body of an answer sent in chunks, of ASCII text. */
        private static String unchunked(String chunks) {
            StringBuilder body = new StringBuilder();
            int at = 0;
            int line = chunks.indexOf("\r\n");
            while (line >= 0) {
                int size = Integer.parseInt(chunks.substring(at, line).split(";")[0].trim(), 16);
                if (size == 0 || line + 2 + size > chunks.length()) {
                    break;
                }
                body.append(chunks, line + 2, line + 2 + size);
                at = line + 2 + size + 2;
                line = chunks.indexOf("\r\n", at);
            }
            return body.toString();
        }
    }

    /** Sends a change whose body has a {@code Content-Length}, as the call below does. */
    private Raw slowCall(String caller, String orderId, byte[] body, int sent, Duration pause) throws Exception {
        return slowCall(caller, orderId, "Content-Length: " + body.length, body, sent, pause);
    }

    /**
     * Sends a change over a socket of its own, as a slow client does: the head at once, with the lines of
     * {@code framing}, then the first {@code sent} bytes of the body one at a time, each after {@code pause}, on a
     * thread of its own; and reads what the host answers until it closes the connection, for 15 s at most.
     */
    private Raw slowCall(String caller, String orderId, String framing, byte[] body, int sent, Duration pause)
            throws Exception {
        return slowCall("POST", "application/json", caller, orderId, framing, body, sent, pause);
    }

    /** Sends a call as the one above does, with its method and the type of its body. */
    private Raw slowCall(String method, String type, String caller, String orderId, String framing, byte[] body,
            int sent, Duration pause) throws Exception {
        return call(method, path(SampleHost.TENANT, orderId), type, framing + "\r\nIdempotency-Key: " + key() + "\r\n"
            + caller, body, sent, pause);
    }

    /** The status of the answer to a change by nobody signed in, whose head announces a body that never comes. */
    private int statusFromTheHead(String type, String orderId) throws IOException {
        try (Socket caller = new Socket("localhost", port)) {
            caller.setSoTimeout(15_000);
            caller.getOutputStream().write(("POST " + path(SampleHost.TENANT, orderId) + " HTTP/1.1\r\n"
                + "Host: localhost\r\nContent-Type: " + type + "\r\nContent-Length: 100\r\n" + ANONYMOUS
                + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            byte[] head = caller.getInputStream().readNBytes(12);
            return Integer.parseInt(new String(head, StandardCharsets.US_ASCII).substring(9));
        }
    }

    /** Sends a call as the ones above do, to the target, with these lines in its head after the type of its body. */
    private Raw call(String method, String target, String type, String lines, byte[] body, int sent, Duration pause)
            throws Exception {
        long started = System.nanoTime();
        try (Socket socket = new Socket("localhost", port)) {
            OutputStream out = socket.getOutputStream();
            out.write((method + " " + target + " HTTP/1.1\r\nHost: localhost\r\nContent-Type: " + type + "\r\n" + lines
                + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            out.flush();
            Thread sender = new Thread(() -> {
                try {
                    for (int next = 0; next < sent; next++) {
                        Thread.sleep(pause.toMillis());
                        out.write(body[next]);
                        out.flush();
                    }
                } catch (IOException | InterruptedException over) {
                    // The host closed the connection, or the call is over.
                }
            }, "slow-caller");
            sender.setDaemon(true);
            sender.start();
            ByteArrayOutputStream answer = new ByteArrayOutputStream();
            long answered = -1;
            long complete = -1;
            long closed = -1;
            InputStream in = socket.getInputStream();
            byte[] buffer = new byte[8192];
            try {
                for (long left = Duration.ofSeconds(15).toNanos(); left > 0;
                        left = Duration.ofSeconds(15).toNanos() - (System.nanoTime() - started)) {
                    socket.setSoTimeout((int) Math.max(1, TimeUnit.NANOSECONDS.toMillis(left)));
                    int read = in.read(buffer);
                    long now = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
                    if (read < 0) {
                        closed = now;
                        break;
                    }
                    if (answered < 0) {
                        answered = now;
                    }
                    answer.write(buffer, 0, read);
                    if (complete < 0 && Raw.whole(answer.toByteArray())) {
                        complete = now;
                    }
                }
            } catch (SocketTimeoutException stillOpen) {
                // The host kept the connection for 15 s.
            } catch (IOException reset) {
                closed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            } finally {
                sender.interrupt();
            }
            return Raw.of(answer.toByteArray(), answered, complete, closed);
        }
    }

    /** Starts listening for the host's lines that a wait for the body of a request ended. */
    private static ListAppender<ILoggingEvent> bodyTimeouts() {
        ListAppender<ILoggingEvent> logged = new ListAppender<>() {
            @Override
            protected void append(ILoggingEvent event) {
                if (event.getFormattedMessage().startsWith("event=request.body_timeout ")) {
                    super.append(event);
                }
            }
        };
        logged.start();
        ((Logger) LoggerFactory.getLogger("io.runtime.orchestrator")).addAppender(logged);
        return logged;
    }

    /** Stops listening, and gives the lines heard for the path. */
    private static List<String> bodyTimeouts(ListAppender<ILoggingEvent> logged, String path) {
        ((Logger) LoggerFactory.getLogger("io.runtime.orchestrator")).detachAppender(logged);
        // The appender takes each line under its own lock.
        synchronized (logged) {
            return logged.list.stream().map(ILoggingEvent::getFormattedMessage)
                .filter(line -> line.contains(" path=" + path + " ")).toList();
        }
    }

    /** The text, followed by as many spaces as make it {@code length} bytes long. */
    private static byte[] padded(String text, int length) {
        return (text + " ".repeat(length - text.length())).getBytes(StandardCharsets.UTF_8);
    }

    private static void assertTooLarge(HttpResponse<String> answer) {
        assertEquals(413, answer.statusCode(), answer.body());
        JsonNode body = JSON.readTree(answer.body());
        assertEquals("endpoint.request_too_large", body.get("errorCode").asString(), answer.body());
        assertTrue(body.hasNonNull("traceId"), answer.body());
    }

    private static void assertViolation(HttpResponse<String> answer, String path, String rule) {
        JsonNode body = JSON.readTree(answer.body());
        assertEquals("endpoint.invalid_request", body.get("errorCode").asString(), answer.body());
        assertEquals(1, body.get("violations").size(), answer.body());
        assertEquals(path, body.get("violations").get(0).get("path").asString(), answer.body());
        assertEquals(rule, body.get("violations").get(0).get("rule").asString(), answer.body());
    }

    private static String key() {
        return UUID.randomUUID().toString();
    }

    private static String path(long tenantId, String orderId) {
        return "/api/platform/sample-orders/" + tenantId + "/orders/" + orderId + "/quantity-adjustments";
    }

    private static int count(JdbcTemplate jdbc, String sql, Object... arguments) {
        return SampleInfrastructure.count(jdbc, sql, arguments);
    }

    private static int quantity(JdbcTemplate jdbc, String orderId) {
        return count(jdbc, "SELECT quantity FROM sample_orders_order WHERE id = ?", Long.valueOf(orderId));
    }

    /** How many {@code SampleOrderQuantityAdjusted} events sample-orders' outbox holds for the order. */
    private static int adjustments(JdbcTemplate jdbc, String orderId) {
        return count(jdbc, "SELECT COUNT(*) FROM sample_orders_outbox WHERE message_type = ? AND partition_key = ?",
            ADJUSTED, "order." + orderId);
    }

    /** Whether sample-shipping's shipment of the order shows this quantity and this version of the order. */
    private static boolean shipped(JdbcTemplate jdbc, String orderId, int quantity, long version) {
        return count(jdbc, "SELECT COUNT(*) FROM sample_shipping_shipment WHERE order_id = ? AND quantity = ?"
            + " AND order_version = ?", orderId, quantity, version) == 1;
    }

    /**
     * Asks for a parameter of every request to {@code /sample-forms/}, before the host's limits on a body, as a filter
     * of the host's own may, and answers it itself with the parameter's value: Tomcat reads a form sent with
     * {@code POST} for it (standard-link plan §11.1, point 2b).
     */
    @Configuration(proxyBeanMethods = false)
    static class FormReader {

        @Bean
        FilterRegistrationBean<Filter> sampleFormReader() {
            FilterRegistrationBean<Filter> reader = new FilterRegistrationBean<>((request, response, chain) -> {
                String tenant = request.getParameter("tenantId");
                response.setContentType("text/plain");
                response.getWriter().write(String.valueOf(tenant));
            });
            reader.addUrlPatterns("/sample-forms/*");
            reader.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
            return reader;
        }

        @Bean
        Uploads sampleUploads() {
            return new Uploads();
        }
    }

    /** A controller of the host's own that takes an upload. */
    @RestController
    static class Uploads {

        @PostMapping(UPLOADS)
        String take(@RequestParam("file") MultipartFile file) {
            return String.valueOf(file.getSize());
        }
    }
}
