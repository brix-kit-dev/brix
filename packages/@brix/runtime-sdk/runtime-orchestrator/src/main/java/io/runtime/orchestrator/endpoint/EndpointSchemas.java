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
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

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
     * Returns the rules an instance breaks, without its values, each once.
     *
     * @param schema the schema
     * @param instance the instance
     * @return the violations, empty when it is valid
     */
    static List<Violation> violations(Compiled schema, JsonNode instance) {
        return schema.schema().validate(instance).stream()
            .map(error -> new Violation(path(schema, error.getInstanceLocation()), error.getKeyword()))
            .distinct()
            .toList();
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
