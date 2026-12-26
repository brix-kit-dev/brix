/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.AbstractList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.networknt.schema.Error;
import com.networknt.schema.ExecutionConfig;
import com.networknt.schema.ExecutionContext;
import com.networknt.schema.ExecutionContextCustomizer;
import com.networknt.schema.OutputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import com.networknt.schema.path.NodePath;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import io.runtime.orchestrator.event.EventPolicies;
import io.runtime.orchestrator.event.PayloadSchemas;
import io.runtime.orchestrator.event.SchemaPatterns;
import io.runtime.orchestrator.event.SchemaTimeoutException;
import io.runtime.orchestrator.invocation.RunningCall;

/**
 * The schemas of endpoint contracts, read from the class path and compiled once (root BRX-RS-MANIFEST-022;
 * standard-link plan L7.2, L7.3). A {@code brix://schemas/<plugin>/<name>/<version>} reference, and each {@code $ref}
 * it makes to another one, resolves to {@code META-INF/brix/schemas/<plugin>/<name>/<version>.json}.
 */
final class EndpointSchemas {

    /** The library's settings, but a pattern reads as JSON Schema says ({@link SchemaPatterns}; point 45k-4c). */
    private static final SchemaRegistryConfig CONFIG = SchemaRegistryConfig.builder(SchemaRegistryConfig.getInstance())
        .regularExpressionFactory(SchemaPatterns.INSTANCE)
        .build();

    private final ClassLoader classes;
    private final ObjectMapper json;
    private final SchemaRegistry registry;
    private final Map<String, Compiled> compiled = new ConcurrentHashMap<>();

    EndpointSchemas(ClassLoader classes, ObjectMapper json) {
        this.classes = Objects.requireNonNull(classes, "classes must not be null");
        this.json = Objects.requireNonNull(json, "json must not be null");
        this.registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12,
            builder -> builder.schemaRegistryConfig(CONFIG).schemas(this::source));
    }

    /**
     * A compiled schema and its document.
     *
     * @param schema the compiled schema
     * @param node the schema document, whose top-level properties type the query and path parameters
     * @param names the member names it and the schemas it refers to declare: the names a violation may show
     */
    record Compiled(Schema schema, JsonNode node, Set<String> names) {

        /**
         * Returns a member name as a violation's path writes it: a JSON Pointer token (RFC 6901) when the schema
         * declares the name, and {@code *} when it does not, since the name is then the caller's data, as an event
         * payload's is (root BRX-RS-MESSAGE-033 item 4; convergence list point 45k-4a).
         *
         * @param name the member name
         * @return its token
         */
        String token(String name) {
            return names.contains(name) ? name.replace("~", "~0").replace("/", "~1") : "*";
        }
    }

    /**
     * One rule an instance breaks.
     *
     * @param path where, as a JSON Pointer into the instance in which a member name the schema does not declare, such
     *     as a map's key, is {@code *}
     * @param rule the schema keyword, such as {@code required} or {@code maximum}
     */
    record Violation(String path, String rule) {
    }

    /**
     * Returns the compiled schema of a reference.
     *
     * @param schemaRef the manifest's {@code schemaRef}
     * @return the schema
     * @throws IllegalStateException when the reference names no schema on the class path: the runtime starts no
     *     endpoint without its schemas, so the call fails rather than go unchecked (convergence list point 45k-2b-1)
     */
    Compiled schema(String schemaRef) {
        return compiled.computeIfAbsent(schemaRef, ref -> {
            String text = source(ref);
            if (text == null) {
                throw EndpointSchemaFiles.notThere(ref);
            }
            JsonNode node = json.readTree(text);
            Set<String> names = PayloadSchemas.declaredNames(EndpointSchemaFiles.withReferred(ref, classes).values()
                .stream().flatMap(Optional::stream).toList());
            return new Compiled(registry.getSchema(SchemaLocation.of(ref), node), node, names);
        });
    }

    /**
     * Returns the rules an instance breaks, without its values, each once: those of the library's first
     * {@value EndpointViolations#MOST} errors.
     *
     * @param schema the schema
     * @param instance the instance
     * @return the violations, empty when it is valid
     * @throws SchemaTimeoutException when the check has not ended by the current call's deadline
     */
    static List<Violation> violations(Compiled schema, JsonNode instance) {
        ExecutionConfig config = schema.schema().createExecutionContext().getExecutionConfig();
        ExecutionContextCustomizer none = null;
        EndpointViolations violations = new EndpointViolations();
        for (Error error : schema.schema().validate(new Execution(config), instance, OutputFormat.DEFAULT, none)) {
            violations.add(path(schema, error.getInstanceLocation()), error.getKeyword());
        }
        return violations.toList();
    }

    /**
     * A check that ends with its call, however many ways a schema has the library try: a {@code oneOf} whose choices
     * both lead back to it doubles them at each level of a request. The library's validators, each of which may use a
     * list of its own, keep their first errors only.
     */
    private static final class Execution extends ExecutionContext {

        /** How much of a place in a schema the log gets: one that leads back to itself has places of any length. */
        private static final int LONGEST_PLACE = 200;

        private Execution(ExecutionConfig config) {
            super(config);
            setErrors(getErrors());
        }

        /** The library calls it before each keyword it checks. */
        @Override
        public void evaluationPathAddLast(String keyword) {
            super.evaluationPathAddLast(keyword);
            if (RunningCall.over()) {
                String at = getEvaluationPath().toString();
                throw new SchemaTimeoutException("keyword " + at.substring(0, Math.min(at.length(), LONGEST_PLACE)));
            }
        }

        @Override
        public void setErrors(List<Error> errors) {
            super.setErrors(errors instanceof FirstErrors ? errors : new FirstErrors(errors));
        }
    }

    /**
     * A list of errors that takes no more once it has enough. An instance that is not valid still has one, so it stays
     * invalid. The errors lie in the list it is made of, which a validator such as {@code oneOf} looks into itself.
     */
    private static final class FirstErrors extends AbstractList<Error> {

        private final List<Error> errors;

        private FirstErrors(List<Error> errors) {
            this.errors = errors;
        }

        @Override
        public boolean add(Error error) {
            return errors.size() < EndpointViolations.MOST && errors.add(error);
        }

        @Override
        public Error get(int index) {
            return errors.get(index);
        }

        @Override
        public int size() {
            return errors.size();
        }

        @Override
        public void clear() {
            errors.clear();
        }
    }

    private static String path(Compiled schema, NodePath at) {
        StringBuilder path = new StringBuilder();
        for (int index = 0; index < at.getNameCount(); index++) {
            Object element = at.getElement(index);
            path.append('/').append(element instanceof String name ? schema.token(name) : String.valueOf(element));
        }
        return path.toString();
    }

    private String source(String iri) {
        String resource = EventPolicies.schemaResource(iri);
        if (resource == null) {
            return null;
        }
        try (InputStream in = classes.getResourceAsStream(resource)) {
            return in == null ? null : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException unreadable) {
            throw new UncheckedIOException("cannot read " + resource, unreadable);
        }
    }
}
