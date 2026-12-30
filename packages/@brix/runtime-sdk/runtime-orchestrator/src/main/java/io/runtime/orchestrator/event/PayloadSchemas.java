/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

import com.networknt.schema.Error;
import com.networknt.schema.ExecutionContext;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaContext;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.dialect.Dialect;
import com.networknt.schema.dialect.Dialects;
import com.networknt.schema.format.Format;
import com.networknt.schema.keyword.AnnotationKeyword;
import com.networknt.schema.keyword.Keyword;
import com.networknt.schema.keyword.UnknownKeywordFactory;
import com.networknt.schema.path.NodePath;
import com.networknt.schema.path.PathType;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The platform's payload validator: it checks an event's payload, as {@link MessagePayloads} writes it, against the
 * JSON Schema the publisher's manifest declares for the event type (standard-link plan D239, D240; root
 * MESSAGE-033). The publish path and the build-time contract of the conformance test jar use it alike, so a payload
 * the contract accepts is one a host accepts (D243).
 *
 * <p>The rules are the same on every host, and neither a host nor a plugin can change them (root BRX-RS-CAP-005):</p>
 * <ul>
 *   <li>JSON Schema 2020-12; a schema that names another dialect does not compile;</li>
 *   <li>{@code format} is asserted: a {@code date-time} is an RFC 3339 date-time with its offset, a {@code date} an
 *       RFC 3339 full-date; an integer whose {@code format} is {@code int32} lies within 32 signed bits, and one whose
 *       {@code format} is {@code int64} or absent within 64, as the contract generator types it;</li>
 *   <li>a keyword that starts with {@code x-brix-} is an annotation: it changes no result and is not logged;</li>
 *   <li>every other keyword means what JSON Schema says: {@code pattern} is not anchored and reads {@code \s} as
 *       ECMA-262 does ({@link SchemaPatterns}), {@code maxLength} counts code points;</li>
 *   <li>a {@code $ref} names a brix schema on the class path, or a place in its own document; every schema it
 *       refers to compiles with it, so a reference that leads nowhere stops the plugin, never an event.</li>
 * </ul>
 * <p>A {@link Violation} names where and which rule, never a value: payloads carry personal data. Where it is
 * names only what the schema itself declares; a member name the schema does not declare, such as a map's key, is
 * the payload's data and is written {@code *}.</p>
 *
 * @author Runtime SDK Team
 * @since 3.3.0
 */
public final class PayloadSchemas {

    private static final String X_BRIX = "x-brix-";
    private static final String REQUIRED = "required";
    private static final String INT64 = "int64";

    /** JSON Schema 2020-12 under its own IRI, so a schema's {@code $schema} of 2020-12 gets these rules too. */
    private static final Dialect DIALECT = Dialect.builder(Dialects.getDraft202012())
        .format(new IntegerRange("int32", BigInteger.valueOf(Integer.MIN_VALUE), BigInteger.valueOf(Integer.MAX_VALUE)))
        .format(new IntegerRange(INT64, BigInteger.valueOf(Long.MIN_VALUE), BigInteger.valueOf(Long.MAX_VALUE)))
        .unknownKeywordFactory(PayloadSchemas::keyword)
        .build();

    /** Every setting the rules depend on, even where it is the library's default. */
    private static final SchemaRegistryConfig CONFIG = SchemaRegistryConfig.builder()
        .formatAssertionsEnabled(true)
        .pathType(PathType.JSON_POINTER)
        .regularExpressionFactory(SchemaPatterns.INSTANCE)
        .typeLoose(false)
        .failFast(false)
        .preloadSchema(true)
        .build();

    /** Reads schema files; payloads are read by {@link MessagePayloads}. */
    private static final JsonMapper FILES = JsonMapper.builder().build();

    /** Where a subschema is a keyword's value, a list of them, or the values of a map of them (2020-12). */
    private static final List<String> ONE_SCHEMA = List.of("additionalProperties", "items", "contains",
        "propertyNames", "if", "then", "else", "not", "unevaluatedItems", "unevaluatedProperties");
    private static final List<String> SCHEMA_LISTS = List.of("prefixItems", "allOf", "anyOf", "oneOf");
    private static final List<String> SCHEMA_MAPS = List.of("properties", "patternProperties", "dependentSchemas",
        "$defs", "definitions");

    private PayloadSchemas() {
    }

    /**
     * Compiles the schema a reference names. {@code brix://schemas/<plugin>/<name>/<version>} is the file
     * {@code META-INF/brix/schemas/<plugin>/<name>/<version>.json} on the class path, and so is each {@code $ref} the
     * schema makes to another one.
     *
     * @param classes the class path that holds the publisher's schemas
     * @param schemaRef the manifest's {@code schemaRef}
     * @return the compiled schema
     * @throws IllegalArgumentException when the reference names no schema on the class path, or the schema or one it
     *     refers to does not compile
     */
    public static Compiled compile(ClassLoader classes, String schemaRef) {
        Objects.requireNonNull(classes, "classes must not be null");
        String resource = EventPolicies.schemaResource(schemaRef);
        if (resource == null) {
            throw new IllegalArgumentException("'" + schemaRef + "' is not a brix://schemas/... reference");
        }
        String text = source(classes, schemaRef);
        if (text == null) {
            throw new IllegalArgumentException("no schema " + resource + " on the class path");
        }
        return compile(classes, schemaRef, readSchema(resource, text));
    }

    /**
     * Compiles a schema document; a {@code $ref} it makes to a brix schema resolves on the class path.
     *
     * @param classes the class path that holds the schemas it refers to
     * @param schema the schema document
     * @return the compiled schema
     * @throws IllegalArgumentException when it, or a schema it refers to, does not compile
     */
    public static Compiled compile(ClassLoader classes, JsonNode schema) {
        Objects.requireNonNull(classes, "classes must not be null");
        Objects.requireNonNull(schema, "schema must not be null");
        String id = schema.path("$id").asString("");
        return compile(classes, id.isBlank() ? "brix://schemas/inline" : id, schema.deepCopy());
    }

    private static Compiled compile(ClassLoader classes, String location, JsonNode schema) {
        int64ByDefault(schema);
        SchemaRegistry registry = SchemaRegistry.withDialect(DIALECT, builder -> builder
            .schemaRegistryConfig(CONFIG)
            .schemas(iri -> normalized(classes, iri)));
        try {
            Schema compiled = registry.getSchema(SchemaLocation.of(location), schema);
            return new Compiled(compiled, referred(classes, registry, location, schema));
        } catch (RuntimeException failure) {
            throw new IllegalArgumentException("the schema " + location + " does not compile: " + failure.getMessage(),
                failure);
        }
    }

    /**
     * Returns the member names schema documents declare under {@code properties} or {@code required}, in any of their
     * subschemas: the names a violation may show. Any other member name, such as a map's key, is the instance's data,
     * which a violation writes {@code *}. An endpoint's request and answer are held to the same rule (convergence list
     * point 45k-4a).
     *
     * @param documents the schema documents: a schema and those it refers to
     * @return the names
     */
    public static Set<String> declaredNames(Collection<JsonNode> documents) {
        Set<String> names = new HashSet<>();
        documents.forEach(document -> eachSchema(document, schema -> declared(schema, names)));
        return Set.copyOf(names);
    }

    /**
     * Compiles every schema the schema refers to, so a {@code $ref} that leads nowhere fails here and not at an event
     * (the library resolves one only when a payload reaches it), and returns the member names they all declare under
     * {@code properties} or {@code required}: the names a violation may show.
     */
    private static Set<String> referred(ClassLoader classes, SchemaRegistry registry, String location,
            JsonNode schema) {
        Set<String> names = new HashSet<>();
        Map<String, JsonNode> documents = new HashMap<>(Map.of(document(location), schema));
        Deque<String> pending = new ArrayDeque<>(List.of(document(location)));
        while (!pending.isEmpty()) {
            String base = pending.poll();
            eachSchema(documents.get(base), each -> {
                declared(each, names);
                JsonNode ref = each.get("$ref");
                if (ref == null || !ref.isString()) {
                    return;
                }
                URI target = URI.create(base).resolve(ref.asString());
                String document = document(target.toString());
                if (!documents.containsKey(document)) {
                    if (EventPolicies.schemaResource(document) == null) {
                        throw new IllegalArgumentException("it refers to " + target
                            + ", which is not a brix://schemas/... reference");
                    }
                    String text = source(classes, document);
                    if (text == null) {
                        throw new IllegalArgumentException("it refers to " + document
                            + ", which is not on the class path");
                    }
                    documents.put(document, readSchema(document, text));
                    registry.getSchema(SchemaLocation.of(document));
                    pending.add(document);
                }
                String fragment = target.getFragment();
                if (fragment != null && fragment.startsWith("/")
                        && documents.get(document).at(fragment).isMissingNode()) {
                    throw new IllegalArgumentException("it refers to " + target + ", which its document does not hold");
                }
            });
        }
        return Set.copyOf(names);
    }

    private static String document(String iri) {
        int fragment = iri.indexOf('#');
        return fragment < 0 ? iri : iri.substring(0, fragment);
    }

    private static void declared(ObjectNode schema, Set<String> names) {
        JsonNode properties = schema.get("properties");
        if (properties != null && properties.isObject()) {
            properties.properties().forEach(entry -> names.add(entry.getKey()));
        }
        JsonNode required = schema.get("required");
        if (required != null && required.isArray()) {
            required.valueStream().filter(JsonNode::isString).forEach(name -> names.add(name.asString()));
        }
    }

    /** A {@code $ref}'s schema, with the same integer rule as the schema that refers to it. */
    private static String normalized(ClassLoader classes, String iri) {
        String text = source(classes, iri);
        if (text == null) {
            return null;
        }
        JsonNode schema = readSchema(iri, text);
        int64ByDefault(schema);
        return schema.toString();
    }

    /**
     * Reads a schema document as its file has it.
     *
     * @param classes the class path that holds the schemas
     * @param schemaRef its {@code brix://schemas/...} reference
     * @return the document, or empty when the reference names no schema on the class path, or one that names itself
     *     otherwise
     * @throws RuntimeException when the file cannot be read or is not JSON
     */
    static Optional<JsonNode> document(ClassLoader classes, String schemaRef) {
        return Optional.ofNullable(source(classes, schemaRef))
            .map(text -> readSchema(schemaRef, text))
            .filter(schema -> schemaRef.equals(schema.path("$id").asString("")));
    }

    private static String source(ClassLoader classes, String iri) {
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

    private static JsonNode readSchema(String where, String text) {
        try {
            return FILES.readTree(text);
        } catch (JacksonException unreadable) {
            throw new IllegalArgumentException("the schema " + where + " is not JSON", unreadable);
        }
    }

    /**
     * Gives every integer schema without a {@code format} the format {@code int64}, so its values lie within 64 signed
     * bits as the contract generator types them (D240).
     */
    private static void int64ByDefault(JsonNode schema) {
        eachSchema(schema, each -> {
            JsonNode type = each.get("type");
            boolean integer = type != null && (type.isString() && "integer".equals(type.asString())
                || type.isArray() && type.valueStream().anyMatch(name -> "integer".equals(name.asString(""))));
            if (integer && !each.has("format")) {
                each.put("format", INT64);
            }
        });
    }

    /**
     * Visits a schema and every subschema it holds. Only the keywords that hold subschemas are walked, never a
     * {@code const}, {@code enum}, {@code default} or {@code examples} value.
     */
    private static void eachSchema(JsonNode node, Consumer<ObjectNode> visit) {
        if (!(node instanceof ObjectNode schema)) {
            return;
        }
        visit.accept(schema);
        ONE_SCHEMA.forEach(keyword -> eachSchema(schema.get(keyword), visit));
        for (String keyword : SCHEMA_LISTS) {
            JsonNode list = schema.get(keyword);
            if (list != null && list.isArray()) {
                list.valueStream().forEach(each -> eachSchema(each, visit));
            }
        }
        for (String keyword : SCHEMA_MAPS) {
            JsonNode map = schema.get(keyword);
            if (map != null && map.isObject()) {
                for (Map.Entry<String, JsonNode> entry : map.properties()) {
                    eachSchema(entry.getValue(), visit);
                }
            }
        }
    }

    /** {@code x-brix-*} is an annotation; any other keyword the dialect does not know is the library's to report. */
    private static Keyword keyword(String name, SchemaContext context) {
        return name.startsWith(X_BRIX)
            ? new AnnotationKeyword(name)
            : UnknownKeywordFactory.getInstance().getKeyword(name, context);
    }

    /**
     * A compiled payload schema.
     */
    public static final class Compiled {

        private final Schema schema;
        private final Set<String> names;

        private Compiled(Schema schema, Set<String> names) {
            this.schema = schema;
            this.names = names;
        }

        /**
         * Returns the rules a payload breaks, without its values.
         *
         * @param payload the payload's JSON, as {@link MessagePayloads#tree(String)} reads it
         * @return the violations, in the order the schema reports them; empty when the payload is valid
         */
        public List<Violation> violations(JsonNode payload) {
            return errors(payload).stream().map(this::violation).distinct().toList();
        }

        /**
         * Returns the library's own report of what does not validate. Its messages may quote the payload's values:
         * a build-time contract may show them, a host logs {@link #violations(JsonNode)} instead.
         *
         * @param payload the payload's JSON, as {@link MessagePayloads#tree(String)} reads it
         * @return what does not validate; empty when the payload is valid
         */
        public List<Error> errors(JsonNode payload) {
            return schema.validate(Objects.requireNonNull(payload, "payload must not be null"));
        }

        private Violation violation(Error error) {
            StringBuilder path = new StringBuilder();
            NodePath at = error.getInstanceLocation();
            for (int index = 0; index < at.getNameCount(); index++) {
                path.append('/').append(token(at.getElement(index)));
            }
            if (REQUIRED.equals(error.getKeyword()) && error.getProperty() != null) {
                path.append('/').append(token(error.getProperty()));
            }
            return new Violation(path.toString(), error.getKeyword());
        }

        /** An array index, or a member name the schema declares; any other name is the payload's data. */
        private String token(Object element) {
            if (element instanceof String name) {
                return names.contains(name) ? name.replace("~", "~0").replace("/", "~1") : "*";
            }
            return String.valueOf(element);
        }
    }

    /**
     * One rule a payload breaks.
     *
     * @param path where, as a JSON Pointer into the payload, in which a member name the schema does not declare,
     *     such as a map's key, is {@code *}; for {@code required}, the missing member; for
     *     {@code additionalProperties}, the object, since the extra member's name is the payload's
     * @param rule the schema keyword, such as {@code maxLength} or {@code format}
     */
    public record Violation(String path, String rule) {

        /**
         * Returns the violation as the WARN line of a refused event writes it.
         *
         * @return {@code /targetId maxLength}; the payload itself is {@code (root)}
         */
        @Override
        public String toString() {
            return (path.isEmpty() ? "(root)" : path) + " " + rule;
        }
    }

    /** An integer {@code format}: a number without a fraction lies in the range; anything else is another rule's. */
    private record IntegerRange(String name, BigInteger min, BigInteger max) implements Format {

        @Override
        public String getName() {
            return name;
        }

        @Override
        public boolean matches(ExecutionContext context, SchemaContext schemaContext, JsonNode node) {
            if (!node.isNumber()) {
                return true;
            }
            BigDecimal value = node.decimalValue();
            if (value.signum() != 0 && value.stripTrailingZeros().scale() > 0) {
                return true;
            }
            BigInteger integer = value.toBigInteger();
            return integer.compareTo(min) >= 0 && integer.compareTo(max) <= 0;
        }
    }
}
