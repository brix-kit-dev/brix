/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.cfg.EnumFeature;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.type.TypeFactory;

import io.runtime.orchestrator.event.MessagePayloads;
import io.runtime.orchestrator.event.SchemaTimeoutException;
import io.runtime.orchestrator.invocation.RunningCall;
import io.runtime.sdk.plugin.EndpointHandler;

/**
 * The runtime's half of an {@link EndpointHandler} (root BRX-RS-MANIFEST-022, §5.4; standard-link plan L7.2,
 * L7.3, D58, D59).
 *
 * <ul>
 *   <li>The request: the body of a {@code POST}, {@code PUT} or {@code PATCH}, or the query parameters of any other
 *   method, together with the path variables, as one JSON object. Parameters are typed by the request schema's
 *   properties: integers, numbers, booleans and arrays of them. Its numbers are the ones the client wrote: a decimal
 *   keeps every digit, and none is longer written out than the host's parser takes one (queue item 7, D123, D124).
 *   The object is checked against the request schema, then read into the handler's {@code I}: the type its class
 *   names, in its {@code implements} clause or through a superclass or an interface. {@code Void} names a request
 *   without parameters, {@code JsonNode} or {@code ObjectNode} the object itself. The runtime starts no handler whose
 *   class names none, such as a lambda, and none that names {@code Object} (convergence list point 45k-2b-3).</li>
 *   <li>The response: the handler's {@code O}, written as a message's payload is, whatever the host's JSON settings
 *   say, and so without a member that has no value (root BRX-RS-MANIFEST-034), checked against the response schema, with
 *   the declared status; a {@code 204} has no body.</li>
 * </ul>
 *
 * <p>Both schemas are there: the runtime starts no endpoint without them (convergence list point 45k-2b-1), and a call
 * that meets one that is not fails.</p>
 */
final class TypedEndpoints {

    private static final Logger log = LoggerFactory.getLogger(TypedEndpoints.class);
    private static final Set<String> BODY_METHODS = Set.of("POST", "PUT", "PATCH");
    private static final TypeFactory TYPES = TypeFactory.createDefaultInstance();

    private final ObjectMapper json;
    private final EndpointSchemas schemas;
    private final int maxDigits;
    private final Map<Class<?>, JavaType> inputs = new ConcurrentHashMap<>();

    TypedEndpoints(ObjectMapper json, ClassLoader classes) {
        this.json = Objects.requireNonNull(json, "json must not be null");
        this.schemas = new EndpointSchemas(classes, json);
        this.maxDigits = EndpointNumbers.maxDigits(json);
    }

    /**
     * The request of a handler.
     *
     * @param value what the handler gets, its {@code I}
     * @param tree the request the schema checked, which a replayed endpoint's fingerprint is taken from
     */
    record Input(Object value, JsonNode tree) {
    }

    /**
     * Builds and checks the request of a handler.
     *
     * @param route the route
     * @param handler its handler
     * @param method the request's method
     * @param body the request body as {@link EndpointRequestBody#read} reads it, with every decimal digit;
     *     {@code null} when the request has none
     * @param query the query parameters
     * @param pathVariables the path variables
     * @return the request
     * @throws EndpointRequestInvalidException when it breaks the request schema or does not read as {@code I}
     * @throws EndpointDeadlineExceededException when the schema's check has not ended by the call's deadline
     * @throws IllegalStateException when a schema is not on the class path, or the handler's class names no request
     *     type: the runtime starts neither
     */
    Input input(EndpointRoute route, EndpointHandler<?, ?> handler, String method, JsonNode body,
            Map<String, List<String>> query, Map<String, String> pathVariables) {
        EndpointContract contract = route.contract();
        // Convergence list point 45k-2b-1: both schemas come first. The runtime starts no endpoint without them, so one
        // that is not there is its own mistake: the call fails before the handler runs, and nothing goes unchecked.
        EndpointSchemas.Compiled schema = schemas.schema(contract.requestSchemaRef());
        schemas.schema(contract.responseSchemaRef());
        // Convergence list point 45k-2b-3: so does the handler's request type. A handler whose class names none gets
        // no request it did not name, and does not run.
        JavaType type = inputs.computeIfAbsent(handler.getClass(), named -> requestType(named).orElse(null));
        if (type == null) {
            throw new IllegalStateException("Endpoint '" + route.endpointId() + "' " + namesNoRequestType(handler)
                + "; the runtime starts no such handler");
        }
        ObjectNode request = json.createObjectNode();
        if (BODY_METHODS.contains(method)) {
            if (body != null) {
                // Standard-link plan queue item 7, D123: the numbers the client wrote, not their nearest doubles. A body
                // that is not an object, the JSON text null among them, is not a request (convergence list point
                // 45k-2b-2).
                if (!body.isObject()) {
                    throw invalid("$", "type");
                }
                request.setAll((ObjectNode) body);
            }
        } else if (query != null) {
            query.forEach((name, values) -> request.set(name, parameter(schema, name, values)));
        }
        pathVariables.forEach((name, value) -> request.set(name, parameter(schema, name, List.of(value))));
        // D124: before anything works on its numbers, the schema check's multipleOf and the fingerprint among them.
        refuse(EndpointNumbers.tooLong(request, maxDigits, schema::token));
        // Convergence list point 45k-4b: text PostgreSQL cannot store, before a handler stores it.
        refuse(EndpointText.unstorable(request, schema::token));
        refuse(violations(route, schema, request));
        if (type.hasRawClass(JsonNode.class) || type.hasRawClass(ObjectNode.class)) {
            return new Input(request, request);
        }
        try {
            return new Input(json.readerFor(type)
                .with(EnumFeature.READ_UNKNOWN_ENUM_VALUES_AS_NULL)
                .readValue(request), request);
        } catch (JacksonException | IllegalArgumentException unreadable) {
            throw invalid("$", "type");
        }
    }

    /**
     * Waits for a handler's response, no longer than the deadline.
     *
     * @param route the route
     * @param stage what the handler returned
     * @param deadline the invocation's deadline
     * @param cancel sets the invocation's cancellation signal
     * @return the response
     * @throws EndpointDeadlineExceededException when the deadline passes first
     */
    static Object await(EndpointRoute route, CompletionStage<?> stage, Instant deadline, Runnable cancel) {
        if (stage == null) {
            throw new IllegalStateException("Endpoint handler '" + route.endpointId() + "' returned no CompletionStage");
        }
        long remaining = Math.max(1, Duration.between(Instant.now(), deadline).toMillis());
        try {
            return stage.toCompletableFuture().get(remaining, TimeUnit.MILLISECONDS);
        } catch (TimeoutException | InterruptedException late) {
            if (late instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            cancel.run();
            stage.toCompletableFuture().cancel(true);
            throw new EndpointDeadlineExceededException(route.endpointId());
        } catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new CompletionException(cause);
        }
    }

    /**
     * Checks a handler's response and answers with the declared status.
     *
     * @param route the route
     * @param result the handler's {@code O}
     * @return the answer
     * @throws EndpointResponseInvalidException when it breaks the response schema
     * @throws EndpointDeadlineExceededException when the schema's check has not ended by the call's deadline
     */
    EndpointResponse output(EndpointRoute route, Object result) {
        EndpointContract contract = route.contract();
        if (contract.status() == 204) {
            return new EndpointResponse(204, null);
        }
        JsonNode tree = MessagePayloads.treeOf(result);
        List<EndpointSchemas.Violation> violations = violations(route, schemas.schema(contract.responseSchemaRef()),
            tree);
        if (!violations.isEmpty()) {
            log.error("event=endpoint.response_invalid plugin={} endpoint={} violations={}", route.pluginId(),
                route.endpointId(), violations);
            throw new EndpointResponseInvalidException(route.endpointId());
        }
        return new EndpointResponse(contract.status(), tree);
    }

    private JsonNode parameter(EndpointSchemas.Compiled schema, String name, List<String> values) {
        JsonNode property = schema.node().path("properties").path(name);
        String type = typeOf(property);
        if ("array".equals(type)) {
            ArrayNode array = json.createArrayNode();
            String items = typeOf(property.path("items"));
            values.forEach(value -> array.add(scalar(items, value)));
            return array;
        }
        if (values.size() != 1) {
            ArrayNode array = json.createArrayNode();
            values.forEach(array::add);
            return array;
        }
        return scalar(type, values.get(0));
    }

    private JsonNode scalar(String type, String value) {
        try {
            return switch (type) {
                case "integer" -> json.getNodeFactory().numberNode(Long.parseLong(value.trim()));
                case "number" -> json.getNodeFactory().numberNode(new BigDecimal(value.trim()));
                case "boolean" -> "true".equals(value) || "false".equals(value)
                    ? json.getNodeFactory().booleanNode(Boolean.parseBoolean(value))
                    : json.getNodeFactory().stringNode(value);
                default -> json.getNodeFactory().stringNode(value);
            };
        } catch (NumberFormatException notANumber) {
            // The schema check reports it as a type the value does not have.
            return json.getNodeFactory().stringNode(value);
        }
    }

    private static String typeOf(JsonNode property) {
        JsonNode type = property.path("type");
        if (type.isArray()) {
            for (JsonNode entry : type) {
                if (!"null".equals(entry.asString())) {
                    return entry.asString();
                }
            }
        }
        return type.asString("string");
    }

    /**
     * Checks a request or a response. Of a check that the deadline has ended the log says where in the schema it was
     * and how long it took: one that took long is slow, and one that did not began when the call's time was nearly up.
     */
    private static List<EndpointSchemas.Violation> violations(EndpointRoute route, EndpointSchemas.Compiled schema,
            JsonNode tree) {
        if (RunningCall.over()) {
            // Not the schema's doing: the body has come late, or the handler has answered late.
            throw new EndpointDeadlineExceededException(route.endpointId());
        }
        long begun = System.nanoTime();
        try {
            return EndpointSchemas.violations(schema, tree);
        } catch (SchemaTimeoutException late) {
            log.warn("event=endpoint.schema_slow plugin={} endpoint={} took_ms={} cause={}", route.pluginId(),
                route.endpointId(), TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begun), late.getMessage());
            throw new EndpointDeadlineExceededException(route.endpointId(), late);
        }
    }

    private static void refuse(List<EndpointSchemas.Violation> violations) {
        if (!violations.isEmpty()) {
            throw new EndpointRequestInvalidException(violations.stream()
                .map(violation -> Map.of("path", violation.path(), "rule", violation.rule()))
                .toList());
        }
    }

    private static EndpointRequestInvalidException invalid(String path, String rule) {
        return new EndpointRequestInvalidException(List.of(Map.of("path", path, "rule", rule)));
    }

    /**
     * The {@code I} a handler's class names, in its {@code implements} clause or through a superclass or an interface,
     * as Jackson resolves it (convergence list point 45k-2b-3).
     *
     * @param handler the handler's class
     * @return its request type; empty when the class names none, as a lambda's or a method reference's does, or names
     *     {@code Object}, which an unbound type variable is too
     */
    static Optional<JavaType> requestType(Class<?> handler) {
        JavaType[] named = TYPES.findTypeParameters(TYPES.constructType(handler), EndpointHandler.class);
        return named.length == 0 || named[0].hasRawClass(Object.class) ? Optional.empty() : Optional.of(named[0]);
    }

    /**
     * Says that a handler's class names no request type, as the rest of a sentence that begins with its endpoint.
     *
     * @param handler the handler
     * @return the words
     */
    static String namesNoRequestType(Object handler) {
        return "has a handler whose class names no request type (" + handler.getClass().getName() + "): the runtime "
            + "reads the request into the I of EndpointHandler<I, O>, so it starts only a class that names an I "
            + "other than Object, Void for a request without parameters; a lambda or a method reference names none";
    }
}
