/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import static io.runtime.orchestrator.endpoint.TestEndpointCalls.NO_BODY;
import static io.runtime.orchestrator.endpoint.TestEndpointCalls.NO_TRACE;
import static io.runtime.orchestrator.endpoint.TestEndpointCalls.bodyOf;
import static io.runtime.orchestrator.endpoint.TestEndpointCalls.bodyText;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.annotation.JsonInclude;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.json.JsonMapper;

import io.runtime.orchestrator.event.conformance.PayloadVectors;
import io.runtime.orchestrator.invocation.RuntimeInvocations;
import io.runtime.sdk.page.PageRequest;
import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.EndpointInvocation;

/**
 * Typed endpoints (root BRX-RS-MANIFEST-022, §5.4; standard-link plan L7.1 to L7.3, L7.8).
 */
class TypedEndpointDispatcherTest {

    record CreateThing(String name, int size, List<String> tags) {
    }

    record Thing(String id, String name) {
    }

    record ListThings(String owner, Integer page, Integer size, List<String> sort) {
    }

    private final AtomicReference<EndpointInvocation<?>> received = new AtomicReference<>();
    private final Boundary boundary = new Boundary();

    final class CreateHandler implements EndpointHandler<CreateThing, Thing> {
        @Override
        public CompletionStage<Thing> handle(EndpointInvocation<CreateThing> invocation) {
            received.set(invocation);
            return CompletableFuture.completedFuture(new Thing("t-1", invocation.body().name()));
        }
    }

    final class ListHandler implements EndpointHandler<ListThings, List<Thing>> {
        @Override
        public CompletionStage<List<Thing>> handle(EndpointInvocation<ListThings> invocation) {
            received.set(invocation);
            return CompletableFuture.completedFuture(List.of());
        }
    }

    /** Names its request type through a superclass, which leaves it open. */
    abstract class Creating<T> implements EndpointHandler<T, Thing> {
        abstract String name(T request);

        @Override
        public CompletionStage<Thing> handle(EndpointInvocation<T> invocation) {
            received.set(invocation);
            return CompletableFuture.completedFuture(new Thing("t-1", name(invocation.body())));
        }
    }

    final class CreateThroughSuperclass extends Creating<CreateThing> {
        @Override
        String name(CreateThing request) {
            return request.name();
        }
    }

    /** Leaves the request type open, for the class that implements it to name. */
    interface Creates<T> extends EndpointHandler<T, Thing> {
    }

    final class CreateThroughInterface implements Creates<CreateThing> {
        @Override
        public CompletionStage<Thing> handle(EndpointInvocation<CreateThing> invocation) {
            received.set(invocation);
            return CompletableFuture.completedFuture(new Thing("t-1", invocation.body().name()));
        }
    }

    /**
     * A handler whose class names the JSON object as its request type, doing what {@code work} does: the runtime starts
     * no lambda handler (convergence list point 45k-2b-3).
     */
    static final class Handling<R> implements EndpointHandler<JsonNode, R> {

        private final Function<EndpointInvocation<JsonNode>, CompletionStage<R>> work;

        Handling(Function<EndpointInvocation<JsonNode>, CompletionStage<R>> work) {
            this.work = work;
        }

        @Override
        public CompletionStage<R> handle(EndpointInvocation<JsonNode> invocation) {
            return work.apply(invocation);
        }
    }

    @Test
    void aTypedPostReadsItsBodyAsTheHandlersRequestAndAnswersWithTheDeclaredStatus() {
        DefaultPluginEndpointDispatcher dispatcher = dispatcher(route("POST", "/api/test/things", new CreateHandler(),
            new EndpointContract(CREATE, THING, 201)));

        EndpointResponse response = dispatcher.invoke("POST", "/api/test/things",
            bodyOf(Map.of("name", "lamp", "size", 2, "tags", List.of("a"))), Map.of(), Map.of(), NO_TRACE);

        assertEquals(new CreateThing("lamp", 2, List.of("a")), received.get().body());
        assertEquals(201, response.status());
        assertEquals("lamp", response.body().get("name").asString());
        assertTrue(boundary.committed);
    }

    @Test
    void aHandlerNamesItsRequestTypeThroughAGenericSuperclassOrAnInterface() {
        // Convergence list point 45k-2b-3: the runtime finds I as Jackson does. A handler that named it only through a
        // superclass or an interface got the JSON object instead of its request.
        for (EndpointHandler<CreateThing, Thing> handler : List.of(new CreateThroughSuperclass(),
                new CreateThroughInterface())) {
            received.set(null);
            DefaultPluginEndpointDispatcher dispatcher = dispatcher(route("POST", "/api/test/things", handler,
                new EndpointContract(CREATE, THING, 201)));

            EndpointResponse response = dispatcher.invoke("POST", "/api/test/things",
                bodyOf(Map.of("name", "lamp", "size", 2, "tags", List.of("a"))), Map.of(), Map.of(), NO_TRACE);

            String name = handler.getClass().getSimpleName();
            assertEquals(new CreateThing("lamp", 2, List.of("a")), received.get().body(), name);
            assertEquals(201, response.status(), name);
        }
    }

    @Test
    void aRequestThatBreaksItsSchemaNamesThePathsAndRulesNotTheValuesAndNeverReachesTheHandler() {
        DefaultPluginEndpointDispatcher dispatcher = dispatcher(route("POST", "/api/test/things", new CreateHandler(),
            new EndpointContract(CREATE, THING, 201)));

        EndpointRequestInvalidException refused = assertThrows(EndpointRequestInvalidException.class,
            () -> dispatcher.invoke("POST", "/api/test/things", bodyOf(Map.of("name", "", "size", 50, "colour", "red")),
                Map.of(), Map.of(), NO_TRACE));

        List<String> rules = refused.violations().stream().map(violation -> violation.get("rule")).sorted().toList();
        assertEquals(List.of("additionalProperties", "maximum", "minLength"), rules);
        assertTrue(refused.violations().stream().anyMatch(violation -> violation.get("path").contains("size")));
        assertFalse(refused.violations().toString().contains("50"), refused.violations().toString());
        assertFalse(refused.violations().toString().contains("red"), refused.violations().toString());
        assertNull(received.get());
    }

    @Test
    void aMemberNameTheSchemaDoesNotDeclareIsWrittenStarAndEachViolationIsListedOnce() {
        // Convergence list point 45k-4a (45k-1's review, finding 6): a map's keys are the caller's, as an event
        // payload's are (root BRX-RS-MESSAGE-033 item 4), so the answer neither repeats them nor lists a rule once for
        // each of them.
        DefaultPluginEndpointDispatcher dispatcher = dispatcher(route("POST", "/api/test/labels",
            TestEndpointHandlers.typed(invocation -> Map.of()),
            new EndpointContract(LABELLED, TestEndpointContracts.ANY_ANSWER, 200)));

        EndpointRequestInvalidException refused = assertThrows(EndpointRequestInvalidException.class,
            () -> dispatcher.invoke("POST", "/api/test/labels",
                bodyOf(Map.of("labels", Map.of("secret-a", 1, "secret-b", 2), "secret-c", "x")), Map.of(), Map.of(),
                NO_TRACE));

        assertEquals(2, refused.violations().size(), refused.violations().toString());
        assertEquals(Set.of(Map.of("path", "/labels/*", "rule", "type"), Map.of("path", "", "rule",
            "additionalProperties")), Set.copyOf(refused.violations()));
    }

    @Test
    void aRequestThatBreaksARuleManyTimesIsToldTheFirst200() {
        // Standard-link plan point 4g of the 22: each of them costs many times the memory of the value that broke it.
        DefaultPluginEndpointDispatcher dispatcher = dispatcher(route("POST", "/api/test/things", new CreateHandler(),
            new EndpointContract(CREATE, THING, 201)));
        String many = String.join(",", Collections.nCopies(1000, "%s"));

        for (String value : List.of("1", "\"\\u0000\"", "1e2000")) {
            EndpointRequestInvalidException refused = assertThrows(EndpointRequestInvalidException.class,
                () -> dispatcher.invoke("POST", "/api/test/things", bodyText("{\"name\": \"a\", \"size\": 2, \"tags\": ["
                    + many.replace("%s", value) + "]}"), Map.of(), Map.of(), NO_TRACE), value);

            assertTrue(refused.violations().size() <= 200, value + ": " + refused.violations().size());
            assertTrue(refused.violations().size() > 100, value + ": " + refused.violations().size());
        }
        assertNull(received.get());
    }

    @Test
    void whicheverRuleARequestBreaksManyTimesItIsToldTheFirst200() {
        // The library's oneOf, anyOf and propertyNames put the errors of an item into its list by themselves.
        DefaultPluginEndpointDispatcher dispatcher = limits(Duration.ofSeconds(30));
        String items = String.join(",", Collections.nCopies(1000, "{}"));
        String names = IntStream.range(1000, 2000).mapToObj(name -> "\"" + name + "\":1")
            .collect(Collectors.joining(","));
        // Each object around the 200 strings has a name of its own that PostgreSQL cannot store.
        String nested = "{\"inner\":".repeat(100) + "[" + String.join(",", Collections.nCopies(200, "\"\\u0000\""))
            + "]" + ",\"\\u0000\":1}".repeat(100);

        for (String body : List.of("{\"oneOf\":[" + items + "]}", "{\"anyOf\":[" + items + "]}",
                "{\"names\":{" + names + "}}", nested)) {
            EndpointRequestInvalidException refused = assertThrows(EndpointRequestInvalidException.class,
                () -> dispatcher.invoke("POST", "/api/test/limits", bodyText(body), Map.of(), Map.of(), NO_TRACE));

            int told = refused.violations().size();
            assertTrue(told >= 1 && told <= 200, body.substring(0, 20) + ": " + told);
        }
    }

    @Test
    void theAnswerToARequestNestedHundredsOfLevelsDeepIsNotManyTimesTheRequest() {
        DefaultPluginEndpointDispatcher dispatcher = limits(Duration.ofSeconds(30));
        String deep = "{\"inner\":".repeat(450) + "[" + String.join(",", Collections.nCopies(200, "\"\\u0000\"")) + "]"
            + "}".repeat(450);

        EndpointRequestInvalidException refused = assertThrows(EndpointRequestInvalidException.class,
            () -> dispatcher.invoke("POST", "/api/test/limits", bodyText(deep), Map.of(), Map.of(), NO_TRACE));

        assertEquals("/inner".repeat(450) + "/0", refused.violations().get(0).get("path"));
        int length = refused.violations().stream().mapToInt(violation -> violation.get("path").length()).sum();
        assertTrue(length < 20_000, "characters of all paths: " + length);
    }

    @Test
    void aSchemaThatFindsTooManyWaysThroughARequestEndsWithTheCallWhichGivesItsPlaceBack() {
        int places = Runtime.getRuntime().availableProcessors();
        DefaultPluginEndpointDispatcher dispatcher = limits(Duration.ofSeconds(1));
        // "\\S+" takes every "@" and "." too, so the pattern tries each way to divide the first one before it gives up.
        // Both choices of a rule look into "all", so each level of the second one is read twice.
        List<EndpointRequestBody> endless = List.of(large("{\"address\":\"" + "@.".repeat(20_000) + " \"}"),
            large("{\"rule\":" + "{\"all\":[".repeat(60) + "{}" + "]}".repeat(60) + "}"));
        ExecutorService callers = Executors.newFixedThreadPool(places);
        try {
            List<Future<EndpointResponse>> calls = new ArrayList<>();
            for (int call = 0; call < places; call++) {
                EndpointRequestBody body = endless.get(call % endless.size());
                calls.add(callers.submit(() -> dispatcher.invoke("POST", "/api/test/limits", body, Map.of(), Map.of(),
                    NO_TRACE)));
            }
            for (Future<EndpointResponse> call : calls) {
                ExecutionException late = assertThrows(ExecutionException.class, () -> call.get(20, TimeUnit.SECONDS));
                assertInstanceOf(EndpointDeadlineExceededException.class, late.getCause());
            }
        } finally {
            callers.shutdownNow();
        }

        assertEquals(200, dispatcher.invoke("POST", "/api/test/limits", large("{\"address\":\"a@b.c\"}"), Map.of(),
            Map.of(), NO_TRACE).status());
    }

    @Test
    void theLogSaysOfALateCheckWhereItWasAndHowLongItTookAndNothingOfTheRequest() {
        ListAppender<ILoggingEvent> logged = new ListAppender<>();
        logged.start();
        List<Logger> loggers = Stream.of("io.runtime.orchestrator.endpoint", "com.networknt.schema")
            .map(name -> (Logger) LoggerFactory.getLogger(name)).toList();
        loggers.forEach(logger -> logger.addAppender(logged));
        try {
            assertThrows(EndpointDeadlineExceededException.class, () -> limits(Duration.ofMillis(500)).invoke("POST",
                "/api/test/limits", bodyText("{\"address\":\"" + "@.".repeat(20_000) + " \"}"), Map.of(), Map.of(),
                NO_TRACE));
        } finally {
            loggers.forEach(logger -> logger.detachAppender(logged));
        }

        List<String> lines = logged.list.stream().filter(line -> line.getLevel().isGreaterOrEqual(Level.WARN))
            .map(ILoggingEvent::getFormattedMessage).toList();
        assertEquals(1, lines.size(), lines::toString);
        assertTrue(lines.get(0).matches("event=endpoint\\.schema_slow plugin=\\S+ endpoint=\\S+ took_ms=[1-9]\\d*"
            + " cause=the call's time was up while the check was at the schema's pattern "
            + Pattern.quote("^\\S+@\\S+\\.\\S+$")), lines::toString);
    }

    @Test
    void aLargeBodyThatIsRefusedGivesItsPlaceBack() {
        DefaultPluginEndpointDispatcher dispatcher = limits(Duration.ofSeconds(2));

        for (int call = 0; call <= Runtime.getRuntime().availableProcessors(); call++) {
            assertThrows(EndpointRequestInvalidException.class, () -> dispatcher.invoke("POST", "/api/test/limits",
                large("{\"address\":1}"), Map.of(), Map.of(), NO_TRACE));
        }

        assertEquals(200, dispatcher.invoke("POST", "/api/test/limits", large("{}"), Map.of(), Map.of(), NO_TRACE)
            .status());
    }

    private static DefaultPluginEndpointDispatcher limits(Duration deadline) {
        DefaultPluginEndpointDispatcher dispatcher = TestEndpointCalls.dispatcher(deadline, TestEndpointCalls.DIRECT);
        dispatcher.replaceSnapshot(List.of(route("POST", "/api/test/limits",
            TestEndpointHandlers.typed(invocation -> Map.of()), new EndpointContract(
                "brix://schemas/test-endpoints/limits-request/1.0.0", TestEndpointContracts.ANY_ANSWER, 200))),
            TenantGrantTable.empty());
        return dispatcher;
    }

    @Test
    void asManyLargeBodiesAsThereAreProcessorsAreReadIntoTreesAtOnceAndASmallOneWaitsForNone() throws Exception {
        // Standard-link plan point 4g of the 22: a tree takes several times the memory of its text.
        int places = Runtime.getRuntime().availableProcessors();
        DefaultPluginEndpointDispatcher dispatcher = dispatcher(route("POST", "/api/test/things", new CreateHandler(),
            new EndpointContract(CREATE, THING, 201)));
        AtomicInteger reading = new AtomicInteger();
        AtomicInteger most = new AtomicInteger();
        CountDownLatch all = new CountDownLatch(places);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService callers = Executors.newFixedThreadPool(places + 3);
        try {
            List<Future<EndpointResponse>> calls = new ArrayList<>();
            for (int call = 0; call < places + 3; call++) {
                calls.add(callers.submit(() -> dispatcher.invoke("POST", "/api/test/things", large(LARGE, () -> {
                    most.accumulateAndGet(reading.incrementAndGet(), Math::max);
                    all.countDown();
                    await(go);
                    reading.decrementAndGet();
                }), Map.of(), Map.of(), NO_TRACE)));
            }
            assertTrue(all.await(10, TimeUnit.SECONDS));
            assertEquals(201, dispatcher.invoke("POST", "/api/test/things", bodyOf(Map.of("name", "small", "size", 2)),
                Map.of(), Map.of(), NO_TRACE).status());
            pause(Duration.ofMillis(200));
            go.countDown();
            for (Future<EndpointResponse> call : calls) {
                assertEquals(201, call.get(10, TimeUnit.SECONDS).status());
            }
        } finally {
            go.countDown();
            callers.shutdownNow();
        }

        assertEquals(places, most.get());
    }

    @Test
    void aLargeBodyWaitsForItsPlaceNoLongerThanTheCallsDeadline() throws Exception {
        int places = Runtime.getRuntime().availableProcessors();
        DefaultPluginEndpointDispatcher dispatcher =
            TestEndpointCalls.dispatcher(Duration.ofMillis(300), TestEndpointCalls.DIRECT);
        dispatcher.replaceSnapshot(List.of(route("POST", "/api/test/things", new CreateHandler(),
            new EndpointContract(CREATE, THING, 201))), TenantGrantTable.empty());
        CountDownLatch all = new CountDownLatch(places);
        CountDownLatch go = new CountDownLatch(1);
        AtomicBoolean read = new AtomicBoolean();
        ExecutorService callers = Executors.newFixedThreadPool(places + 1);
        try {
            for (int call = 0; call < places; call++) {
                callers.submit(() -> dispatcher.invoke("POST", "/api/test/things", large(LARGE, () -> {
                    all.countDown();
                    await(go);
                }), Map.of(), Map.of(), NO_TRACE));
            }
            assertTrue(all.await(10, TimeUnit.SECONDS));

            Future<EndpointResponse> late = callers.submit(() -> dispatcher.invoke("POST", "/api/test/things",
                large(LARGE, () -> read.set(true)), Map.of(), Map.of(), NO_TRACE));

            ExecutionException refused = assertThrows(ExecutionException.class, () -> late.get(10, TimeUnit.SECONDS));
            assertInstanceOf(EndpointDeadlineExceededException.class, refused.getCause());
            assertFalse(read.get());
        } finally {
            go.countDown();
            callers.shutdownNow();
        }
    }

    /** A body that takes a place, as one of more than 16 KiB does. */
    private static EndpointRequestBody large(String text) {
        return large(text, () -> { });
    }

    /** A body that takes a place, and does something while it is read. */
    private static EndpointRequestBody large(String text, Runnable whileRead) {
        return new EndpointRequestBody() {
            @Override
            public int receive(int longest) {
                return 100_000;
            }

            @Override
            public JsonNode read(int longest) {
                whileRead.run();
                return bodyText(text).read(longest);
            }
        };
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, TimeUnit.SECONDS));
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void textPostgreSqlCannotStoreIsRefusedWhereverTheRequestHasItAndNeverReachesTheHandler() {
        // Convergence list point 45k-4b (§10.221): a text column refuses U+0000, and the driver writes half of a
        // surrogate pair as '?', so such a call failed with 500 or stored other text than it answered. A pair is text.
        DefaultPluginEndpointDispatcher dispatcher = dispatcher(route("POST", "/api/test/things", new CreateHandler(),
            new EndpointContract(CREATE, THING, 201)));

        EndpointRequestInvalidException refused = assertThrows(EndpointRequestInvalidException.class,
            () -> dispatcher.invoke("POST", "/api/test/things", bodyText("{\"name\": \"a\\u0000b\", \"size\": 2, "
                + "\"tags\": [\"\\ud83d\\ude00\", \"x\\ud800\", \"\\udc00\\ud800\"]}"), Map.of(), Map.of(), NO_TRACE));

        assertEquals(List.of(Map.of("path", "/name", "rule", "type"), Map.of("path", "/tags/1", "rule", "type"),
            Map.of("path", "/tags/2", "rule", "type")), refused.violations());
        assertNull(received.get());
    }

    @Test
    void aMemberNamePostgreSqlCannotStoreIsRefusedAtItsObjectWithoutTheName() {
        // Convergence list point 45k-4b: a map's key is stored too, in a JSON column; the name is the caller's.
        DefaultPluginEndpointDispatcher dispatcher = dispatcher(route("POST", "/api/test/labels",
            TestEndpointHandlers.typed(invocation -> Map.of()),
            new EndpointContract(LABELLED, TestEndpointContracts.ANY_ANSWER, 200)));

        EndpointRequestInvalidException refused = assertThrows(EndpointRequestInvalidException.class,
            () -> dispatcher.invoke("POST", "/api/test/labels",
                bodyText("{\"labels\": {\"a\\u0000\": \"x\", \"b\": \"\\udfff\"}}"), Map.of(), Map.of(), NO_TRACE));

        assertEquals(List.of(Map.of("path", "/labels", "rule", "propertyNames"),
            Map.of("path", "/labels/*", "rule", "type")), refused.violations());
    }

    @Test
    void aQueryParameterOrAPathVariablePostgreSqlCannotStoreIsRefusedToo() {
        DefaultPluginEndpointDispatcher dispatcher = dispatcher(route("GET", "/api/test/owners/{owner}/things",
            new ListHandler(), new EndpointContract(LIST, TestEndpointContracts.ANY_ANSWER, 200)));

        EndpointRequestInvalidException refused = assertThrows(EndpointRequestInvalidException.class,
            () -> dispatcher.invoke("GET", "/api/test/owners/o\0/things", NO_BODY,
                Map.of("sort", List.of("name\0")), Map.of(), NO_TRACE));

        assertEquals(Set.of(Map.of("path", "/sort/0", "rule", "type"), Map.of("path", "/owner", "rule", "type")),
            Set.copyOf(refused.violations()));
        assertEquals(2, refused.violations().size(), refused.violations().toString());
        assertNull(received.get());
    }

    @Test
    void aRequestSchemasPatternReadsWhiteSpaceAsEcma262Does() {
        // Convergence list point 45k-4c (45k-1's review, finding 3): "\\S" refused a name of ASCII spaces only, so
        // one of full-width spaces reached the handler. JSON Schema reads a pattern's \s as ECMA-262 does.
        DefaultPluginEndpointDispatcher dispatcher = dispatcher(route("POST", "/api/test/names",
            TestEndpointHandlers.typed(invocation -> Map.of()),
            new EndpointContract(NAMED, TestEndpointContracts.ANY_ANSWER, 200)));

        EndpointRequestInvalidException refused = assertThrows(EndpointRequestInvalidException.class,
            () -> dispatcher.invoke("POST", "/api/test/names",
                bodyText("{\"name\": \"\\u3000\\u2003\", \"nickname\": \"a\\u00a0b\"}"), Map.of(), Map.of(), NO_TRACE));
        assertEquals(Set.of(Map.of("path", "/name", "rule", "pattern"), Map.of("path", "/nickname", "rule", "pattern")),
            Set.copyOf(refused.violations()));
        assertEquals(2, refused.violations().size(), refused.violations().toString());

        EndpointResponse answered = dispatcher.invoke("POST", "/api/test/names",
            bodyText("{\"name\": \"a\\u3000\", \"nickname\": \"ab\"}"), Map.of(), Map.of(), NO_TRACE);
        assertEquals(200, answered.status());
    }

    @Test
    void aGetReadsItsQueryParametersAndPathVariablesTypedByTheSchema() {
        DefaultPluginEndpointDispatcher dispatcher = dispatcher(route("GET", "/api/test/owners/{owner}/things",
            new ListHandler(), new EndpointContract(LIST, TestEndpointContracts.ANY_ANSWER, 200)));

        dispatcher.invoke("GET", "/api/test/owners/o-1/things",
            NO_BODY, Map.of("page", List.of("2"), "size", List.of("5"), "sort", List.of("name,desc")), Map.of(),
            NO_TRACE);

        ListThings request = (ListThings) received.get().body();
        assertEquals(new ListThings("o-1", 2, 5, List.of("name,desc")), request);
        PageRequest page = PageRequest.of(request.page(), request.size(), request.sort());
        assertEquals(5, page.offset());
        assertTrue(page.sort().get(0).descending());
        assertThrows(EndpointRequestInvalidException.class, () -> dispatcher.invoke("GET",
            "/api/test/owners/o-1/things", NO_BODY, Map.of("size", List.of("500")), Map.of(), NO_TRACE));
        assertThrows(EndpointRequestInvalidException.class, () -> dispatcher.invoke("GET",
            "/api/test/owners/o-1/things", NO_BODY, Map.of("page", List.of("two")), Map.of(), NO_TRACE));
    }

    @Test
    void aRequestSchemaThatIsNotThereIsTheRuntimesFailureNotARequestLeftUnchecked() {
        // Convergence list point 45k-2b-1: the runtime starts no endpoint without its schemas, so a route that names
        // one the class path lacks is its own mistake. The handler does not run, with the request or the answer
        // unchecked.
        DefaultPluginEndpointDispatcher dispatcher = dispatcher(route("POST", "/api/test/things", new CreateHandler(),
            new EndpointContract(ABSENT, THING, 201)));

        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> dispatcher.invoke("POST",
            "/api/test/things", bodyOf(Map.of("name", "lamp", "size", 2)), Map.of(), Map.of(), NO_TRACE));

        assertTrue(failure.getMessage().contains(ABSENT), failure.getMessage());
        assertNull(received.get());
    }

    @Test
    void aResponseSchemaThatIsNotThereIsTheRuntimesFailureNotAnAnswerLeftUnchecked() {
        DefaultPluginEndpointDispatcher dispatcher = dispatcher(route("POST", "/api/test/things", new CreateHandler(),
            new EndpointContract(CREATE, ABSENT, 201)));

        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> dispatcher.invoke("POST",
            "/api/test/things", bodyOf(Map.of("name", "lamp", "size", 2)), Map.of(), Map.of(), NO_TRACE));

        assertTrue(failure.getMessage().contains(ABSENT), failure.getMessage());
        assertNull(received.get());
        assertFalse(boundary.committed);
    }

    @Test
    void aResponseThatBreaksItsSchemaIsAnInternalFailureAndItsUnitOfWorkRollsBack() {
        EndpointHandler<JsonNode, Thing> broken =
            new Handling<>(invocation -> CompletableFuture.completedFuture(new Thing("", "x")));
        DefaultPluginEndpointDispatcher dispatcher = dispatcher(route("POST", "/api/test/things", broken,
            new EndpointContract(NO_REQUEST, THING, 200)));

        assertThrows(EndpointResponseInvalidException.class,
            () -> dispatcher.invoke("POST", "/api/test/things", bodyOf(Map.of()), Map.of(), Map.of(), NO_TRACE));
        assertFalse(boundary.committed);
    }

    @Test
    void anAnswerIsWrittenAsAMessagesPayloadIsWhateverTheHostsJsonSettingsSay() throws Exception {
        // Root BRX-RS-MANIFEST-034 (standard-link plan §11.1, item 15 of the 22): the vector every payload is written as.
        JsonMapper host = JsonMapper.builder()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .enable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS)
            .changeDefaultPropertyInclusion(included -> JsonInclude.Value.construct(JsonInclude.Include.ALWAYS,
                JsonInclude.Include.ALWAYS))
            .build();
        DefaultPluginEndpointDispatcher dispatcher = TestEndpointCalls.dispatcher(Duration.ofSeconds(5), boundary, host);
        dispatcher.replaceSnapshot(List.of(route("GET", "/api/test/charge",
            new Handling<>(invocation -> CompletableFuture.completedFuture(PayloadVectors.CHARGE)),
            new EndpointContract(NO_REQUEST, ANY_ANSWER, 200))), TenantGrantTable.empty());
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/test/charge");

        ResponseEntity<Object> answer = TestEndpointCalls.controller(dispatcher, () -> null, host).dispatch(request);

        assertEquals(PayloadVectors.CHARGE_JSON, new String((byte[]) answer.getBody(), StandardCharsets.UTF_8));
    }

    @Test
    void aHandlerThatNamesTheJsonObjectGetsItAndA204HasNoBody() {
        EndpointHandler<JsonNode, Void> remove = new Handling<>(invocation -> {
            received.set(invocation);
            return CompletableFuture.completedFuture(null);
        });
        DefaultPluginEndpointDispatcher dispatcher = dispatcher(route("DELETE", "/api/test/things/{id}", remove,
            new EndpointContract(BY_ID, TestEndpointContracts.NO_CONTENT, 204)));

        EndpointResponse response = dispatcher.invoke("DELETE", "/api/test/things/t-9", NO_BODY,
            Map.of(), Map.of(), NO_TRACE);

        assertEquals("t-9", ((JsonNode) received.get().body()).get("id").asString());
        assertEquals(204, response.status());
        assertNull(response.body());
    }

    @Test
    void aHandlerWhoseClassNamesNoRequestTypeIsTheRuntimesFailureNotARequestHandedOverAsJson() {
        // Convergence list point 45k-2b-3: the runtime starts no such handler, so a route that holds one is its own
        // mistake. The handler does not run, and gets no request it did not name.
        EndpointHandler<JsonNode, Void> lambda = invocation -> {
            received.set(invocation);
            return CompletableFuture.completedFuture(null);
        };
        DefaultPluginEndpointDispatcher dispatcher = dispatcher(route("DELETE", "/api/test/things/{id}", lambda,
            new EndpointContract(BY_ID, TestEndpointContracts.NO_CONTENT, 204)));

        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> dispatcher.invoke("DELETE",
            "/api/test/things/t-9", NO_BODY, Map.of(), Map.of(), NO_TRACE));

        assertTrue(failure.getMessage().contains("names no request type"), failure.getMessage());
        assertNull(received.get());
        assertFalse(boundary.committed);
    }

    @Test
    void aHandlerThatPassesItsDeadlineIsCancelledAndTheCallFails() {
        EndpointHandler<JsonNode, Thing> slow = new Handling<>(invocation -> {
            received.set(invocation);
            return new CompletableFuture<>();
        });
        DefaultPluginEndpointDispatcher dispatcher = TestEndpointCalls.dispatcher(Duration.ofMillis(200), boundary);
        dispatcher.replaceSnapshot(List.of(route("GET", "/api/test/slow", slow,
            new EndpointContract(NO_REQUEST, THING, 200))), TenantGrantTable.empty());

        assertThrows(EndpointDeadlineExceededException.class,
            () -> dispatcher.invoke("GET", "/api/test/slow", NO_BODY, Map.of(), Map.of(), NO_TRACE));
        assertTrue(received.get().cancellation().isCancelled());
        assertFalse(boundary.committed);
    }

    @Test
    void aHandlerThatAnswersAfterItsDeadlineIsCancelledAndCommitsNothing() {
        // Standard-link plan queue item 6 (D122): it did its work synchronously and ran past the deadline.
        EndpointHandler<JsonNode, Thing> late = new Handling<>(invocation -> {
            received.set(invocation);
            pause(Duration.ofMillis(300));
            return CompletableFuture.completedFuture(new Thing("t-1", "lamp"));
        });
        DefaultPluginEndpointDispatcher dispatcher = TestEndpointCalls.dispatcher(Duration.ofMillis(200), boundary);
        dispatcher.replaceSnapshot(List.of(route("POST", "/api/test/late", late,
            new EndpointContract(NO_REQUEST, THING, 200))), TenantGrantTable.empty());

        assertThrows(EndpointDeadlineExceededException.class,
            () -> dispatcher.invoke("POST", "/api/test/late", bodyOf(Map.of()), Map.of(), Map.of(), NO_TRACE));
        assertTrue(received.get().cancellation().isCancelled());
        assertFalse(boundary.committed);
    }

    @Test
    void aRouteWithoutAUnitOfWorkAlsoAnswersALateHandlerWith504() {
        // An operational module's route: the owner commits its writes itself, so the outcome is unknown.
        EndpointHandler<JsonNode, Thing> late = new Handling<>(invocation -> {
            received.set(invocation);
            pause(Duration.ofMillis(300));
            return CompletableFuture.completedFuture(new Thing("t-1", "lamp"));
        });
        DefaultPluginEndpointDispatcher dispatcher =
            TestEndpointCalls.dispatcher(Duration.ofMillis(200), TestEndpointCalls.DIRECT);
        dispatcher.replaceSnapshot(List.of(route("POST", "/api/test/late", late,
            new EndpointContract(NO_REQUEST, THING, 200))), TenantGrantTable.empty());

        assertThrows(EndpointDeadlineExceededException.class,
            () -> dispatcher.invoke("POST", "/api/test/late", bodyOf(Map.of()), Map.of(), Map.of(), NO_TRACE));
        assertTrue(received.get().cancellation().isCancelled());
    }

    @Test
    void aHandlerIsToldAtTheDeadlineItselfAndSoAreTheQueriesItMakes() {
        // Waits and connections design §3.1: the signal came once the handler had returned, and never to its queries,
        // which take theirs from the call the handler runs in.
        AtomicReference<Boolean> queriesAreTold = new AtomicReference<>();
        EndpointHandler<JsonNode, Thing> looksNow = new Handling<>(invocation -> {
            received.set(invocation);
            long end = System.nanoTime() + Duration.ofSeconds(20).toNanos();
            while (!invocation.cancellation().isCancelled() && System.nanoTime() - end < 0) {
                LockSupport.parkNanos(1_000_000);
            }
            queriesAreTold.set(RuntimeInvocations.current().orElseThrow().cancellation().isCancelled());
            return CompletableFuture.completedFuture(new Thing("t-1", "lamp"));
        });
        DefaultPluginEndpointDispatcher dispatcher = TestEndpointCalls.dispatcher(Duration.ofMillis(200), boundary);
        dispatcher.replaceSnapshot(List.of(route("POST", "/api/test/looks", looksNow,
            new EndpointContract(NO_REQUEST, THING, 200))), TenantGrantTable.empty());
        long started = System.nanoTime();

        assertThrows(EndpointDeadlineExceededException.class,
            () -> dispatcher.invoke("POST", "/api/test/looks", bodyOf(Map.of()), Map.of(), Map.of(), NO_TRACE));

        assertTrue(System.nanoTime() - started < Duration.ofSeconds(10).toNanos(), "it looked until it gave up");
        assertTrue(queriesAreTold.get());
        assertFalse(boundary.committed);
        assertFalse(Thread.currentThread().isInterrupted(), "the interrupt ended with the call");
    }

    @Test
    void aHandlerThatAnswersInTimeCommits() {
        EndpointHandler<JsonNode, Thing> prompt = new Handling<>(invocation -> {
            received.set(invocation);
            return CompletableFuture.completedFuture(new Thing("t-1", "lamp"));
        });
        DefaultPluginEndpointDispatcher dispatcher = TestEndpointCalls.dispatcher(Duration.ofMillis(200), boundary);
        dispatcher.replaceSnapshot(List.of(route("POST", "/api/test/prompt", prompt,
            new EndpointContract(NO_REQUEST, THING, 200))), TenantGrantTable.empty());

        dispatcher.invoke("POST", "/api/test/prompt", bodyOf(Map.of()), Map.of(), Map.of(), NO_TRACE);

        assertFalse(received.get().cancellation().isCancelled());
        assertTrue(boundary.committed);
    }

    /** Works on for so long, as a handler does that does not look at the interrupt it gets at its deadline. */
    private static void pause(Duration duration) {
        long end = System.nanoTime() + duration.toNanos();
        while (System.nanoTime() - end < 0) {
            LockSupport.parkNanos(end - System.nanoTime());
        }
    }

    private static final String CREATE = "brix://schemas/test-endpoints/create-thing-request/1.0.0";
    private static final String THING = "brix://schemas/test-endpoints/thing/1.0.0";
    private static final String LARGE = "{\"name\": \"large\", \"size\": 2}";
    private static final String LIST = "brix://schemas/test-endpoints/list-things-request/1.0.0";
    private static final String LABELLED = "brix://schemas/test-endpoints/labelled-request/1.0.0";
    private static final String NAMED = "brix://schemas/test-endpoints/named-request/1.0.0";
    private static final String ANY_ANSWER = "brix://schemas/test-endpoints/any-answer/1.0.0";
    private static final String ABSENT = "brix://schemas/test-endpoints/absent/1.0.0";
    private static final String NO_REQUEST = "brix://schemas/test-endpoints/no-request/1.0.0";
    private static final String BY_ID = "brix://schemas/test-endpoints/thing-by-id-request/1.0.0";

    private DefaultPluginEndpointDispatcher dispatcher(EndpointRoute route) {
        DefaultPluginEndpointDispatcher dispatcher = TestEndpointCalls.dispatcher(Duration.ofSeconds(5), boundary);
        dispatcher.replaceSnapshot(List.of(route), TenantGrantTable.empty());
        return dispatcher;
    }

    private static EndpointRoute route(String method, String path, EndpointHandler<?, ?> handler,
            EndpointContract contract) {
        return new EndpointRoute("test-plugin", "test.endpoint.v1", method, path,
            TestEndpointAccessPolicies.anonymous(), handler, contract);
    }

    /** A unit of work that commits when the call returns and rolls back when it throws. */
    private static final class Boundary implements TestEndpointCalls.Direct {

        volatile boolean committed;

        @Override
        public EndpointResponse invoke(EndpointRoute route, EndpointInvocation<?> invocation,
                Supplier<EndpointResponse> handlerCall) {
            EndpointResponse answer = handlerCall.get();
            committed = true;
            return answer;
        }
    }
}
