/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamWriteFeature;
import tools.jackson.core.TokenStreamFactory;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.core.json.JsonWriteFeature;
import tools.jackson.databind.BeanDescription;
import tools.jackson.databind.DeserializationConfig;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.cfg.EnumFeature;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.deser.BeanDeserializerBuilder;
import tools.jackson.databind.deser.CreatorProperty;
import tools.jackson.databind.deser.ValueDeserializerModifier;
import tools.jackson.databind.exc.InvalidDefinitionException;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.type.LogicalType;

/**
 * The platform's payload codec: it writes and reads the payload of every event and command, whatever the host
 * configures for Jackson (standard-link plan D231–D233).
 *
 * <p>The payload's format is its JSON value, by these rules (D231):</p>
 * <ul>
 *   <li>a member is named after the record component, and a member whose value is null or an empty
 *       {@code Optional} is left out, of a record and of a map (D232, D243);</li>
 *   <li>a string is UTF-8, with no escape for a character outside ASCII; an integer is a JSON integer; a
 *       {@code BigDecimal} is a JSON number with its scale, in plain notation ({@code 10.50}, {@code 1000}, never
 *       {@code 1E+3}); a boolean is {@code true} or {@code false};</li>
 *   <li>an {@code Instant} is RFC 3339 in UTC ({@code 2026-12-08T11:30:16.120Z}); a {@code LocalDate} is
 *       {@code 2026-12-31};</li>
 *   <li>an enum is its constant's name, never its {@code toString()} or its index; a list is always an array, even
 *       with one element.</li>
 * </ul>
 * <p>A payload is read into the handler's type: a member the type does not know is ignored (root
 * BRX-RS-CAP-020); an enum value the type does not know reads as null, so an optional property is empty and a
 * type that requires the property refuses the payload (CAP-021); a missing member reads as null, and a type that has a
 * primitive for it refuses the payload (MESSAGE-032 item 4); a number reads exactly, into a {@code BigDecimal} with its
 * scale, and one with a decimal point never into an integer; a date-time does not read into a date, nor a number into
 * an enum or a boolean. The order of members, white space and escapes are not part of the format: PostgreSQL stores the
 * outbox's payload as JSONB, which reorders and spaces it.</p>
 * <p>The mapper is built here and is not a bean: no {@code spring.jackson.*} property, customizer, module or other
 * mapper of the host or a plugin reaches it. It starts from Jackson 2's defaults, as the platform's hosts have
 * written payloads since 3.3.0, and names every setting the rules depend on, even where it is the default, so
 * that a new Jackson default cannot change them either.</p>
 *
 * @author Runtime SDK Team
 * @since 3.3.0
 */
public final class MessagePayloads {

    // It keeps no names it has read: a payload may hold some that a caller chose (point 4c of the 22).
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
            .disable(TokenStreamFactory.Feature.CANONICALIZE_PROPERTY_NAMES).build())
        .configureForJackson2()
        // What the platform's starter sets for its hosts' mapper, which wrote every payload before this codec.
        .enable(MapperFeature.DETECT_PARAMETER_NAMES)
        .disable(MapperFeature.DEFAULT_VIEW_INCLUSION)
        .disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS)
        .disable(DateTimeFeature.WRITE_DURATIONS_AS_TIMESTAMPS)
        .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        // D231: an Instant keeps every digit of its fraction, written and read.
        .disable(DateTimeFeature.TRUNCATE_TO_MSECS_ON_WRITE)
        .disable(DateTimeFeature.TRUNCATE_TO_MSECS_ON_READ)
        // D231: an enum is its constant's name, read back by its name; a value the type does not know is null.
        .disable(EnumFeature.WRITE_ENUMS_USING_TO_STRING)
        .disable(EnumFeature.WRITE_ENUMS_USING_INDEX)
        .disable(EnumFeature.WRITE_ENUMS_TO_LOWERCASE)
        .disable(EnumFeature.READ_ENUMS_USING_TO_STRING)
        .enable(EnumFeature.READ_UNKNOWN_ENUM_VALUES_AS_NULL)
        // D231: a list is always an array; numbers are numbers, a BigDecimal in plain notation with its scale.
        .disable(SerializationFeature.WRITE_SINGLE_ELEM_ARRAYS_UNWRAPPED)
        .disable(JsonWriteFeature.WRITE_NUMBERS_AS_STRINGS)
        .enable(StreamWriteFeature.WRITE_BIGDECIMAL_AS_PLAIN)
        .disable(JsonWriteFeature.ESCAPE_NON_ASCII)
        // D231: numbers read exactly, and a tree keeps a decimal's scale. An integer type would keep the 10 of 10.50.
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
        .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
        // A value of another kind is refused and not made to fit, which gave a value nobody sent: the date of a
        // date-time, the days since 1970, the constant at an index, true for every number but 0. A date-time keeps its
        // offset (D412).
        .defaultLeniency(false)
        .enable(EnumFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
        .withCoercionConfig(LogicalType.Boolean,
            booleans -> booleans.setCoercion(CoercionInputShape.Integer, CoercionAction.Fail))
        .disable(DateTimeFeature.ADJUST_DATES_TO_CONTEXT_TIME_ZONE)
        // D231: a missing member reads as null. A primitive cannot hold that, so the payload does not decode, where it
        // used to read as 0 or false, a value nobody sent (root BRX-RS-MESSAGE-032 item 4; D412).
        .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
        .addModule(new SimpleModule("io.runtime.payloads").setDeserializerModifier(new PrimitivesByConstructor()))
        // D232: a member whose value is null or an empty Optional is left out, of a record, a map or a tree. A map's
        // values are typed Object, which NON_ABSENT does not see as an Optional, so a filter leaves them out (D243).
        .changeDefaultPropertyInclusion(inclusion -> JsonInclude.Value.construct(JsonInclude.Include.NON_ABSENT,
            JsonInclude.Include.CUSTOM, null, AbsentValue.class))
        .disable(JsonNodeFeature.WRITE_NULL_PROPERTIES)
        .build();

    private MessagePayloads() {
    }

    /**
     * The filter of a map's values and of an {@code Optional}'s content: Jackson leaves out a value this equals, so a
     * map leaves out a null and an empty {@code Optional} as a record does (D232, D243).
     */
    private static final class AbsentValue {

        @Override
        public boolean equals(Object value) {
            return value == null || value instanceof java.util.Optional<?> optional && optional.isEmpty();
        }

        @Override
        public int hashCode() {
            return 0;
        }
    }

    /**
     * Refuses a type with a primitive that its constructor does not take, which a record never has. Jackson makes the
     * object first and then sets the members that came, so such a primitive stays 0 or false without a word when its
     * member did not come (root BRX-RS-MESSAGE-032 item 4; D412). It is one that a setter takes, or a field: its setter
     * may take a {@code Boolean}, or there may be none.
     */
    private static final class PrimitivesByConstructor extends ValueDeserializerModifier {

        private static final long serialVersionUID = 1L;

        @Override
        public BeanDeserializerBuilder updateBuilder(DeserializationConfig config, BeanDescription.Supplier type,
                BeanDeserializerBuilder builder) {
            Set<String> taken = new HashSet<>();
            builder.getProperties().forEachRemaining(member -> {
                if (member instanceof CreatorProperty) {
                    taken.add(member.getName());
                } else if (member.getType().isPrimitive()) {
                    throw unread(member.getName(), type.getBeanClass());
                }
            });
            for (Class<?> owner = type.getBeanClass(); owner != null && !owner.isRecord();
                    owner = owner.getSuperclass()) {
                for (Field field : owner.getDeclaredFields()) {
                    if (field.getType().isPrimitive() && !taken.contains(field.getName())
                            && !Modifier.isStatic(field.getModifiers())
                            && !Modifier.isTransient(field.getModifiers())) {
                        throw unread(field.getName(), owner);
                    }
                }
            }
            return builder;
        }

        private static IllegalArgumentException unread(String member, Class<?> owner) {
            return new IllegalArgumentException("'" + member + "' of " + owner.getName() + " is a primitive that its "
                + "constructor does not take, so it would be 0 or false when it is missing: make the type a record");
        }
    }

    /**
     * Refuses a type that no payload decodes to, when its plugin starts: each message would be parked, from the first
     * on.
     *
     * @param type a handler's payload type
     * @throws IllegalArgumentException when nothing decodes to {@code type}
     */
    public static void requireReadable(Class<?> type) {
        try {
            JSON.readerFor(type).readValue("{}");
        } catch (InvalidDefinitionException unreadable) {
            throw new IllegalArgumentException(
                "no payload decodes to " + type.getName() + ": " + unreadable.getOriginalMessage(), unreadable);
        } catch (JacksonException missing) {
            // A payload can decode to it; this one lacks the members it needs.
        }
    }

    /**
     * Writes a payload as the JSON the outbox records and the transports carry.
     *
     * @param payload the typed payload
     * @return its JSON
     * @throws tools.jackson.core.JacksonException when it cannot be written as JSON
     */
    public static String write(Object payload) {
        return JSON.writeValueAsString(payload);
    }

    /**
     * Reads a payload.
     *
     * @param payload the payload's JSON
     * @param type the handler's payload type
     * @param <T> payload type
     * @return the payload
     * @throws tools.jackson.core.JacksonException when it does not decode to {@code type}
     */
    public static <T> T read(String payload, Class<T> type) {
        return JSON.readerFor(type).readValue(payload);
    }

    /**
     * Reads a payload.
     *
     * @param payload the payload's JSON tree, as {@link #tree(String)} reads it
     * @param type the handler's payload type
     * @param <T> payload type
     * @return the payload
     * @throws tools.jackson.core.JacksonException when it does not decode to {@code type}
     */
    public static <T> T read(JsonNode payload, Class<T> type) {
        return JSON.readerFor(type).readValue(payload);
    }

    /**
     * Writes a value as the tree of the JSON {@link #write(Object)} writes, for an endpoint's answer (root
     * BRX-RS-MANIFEST-034).
     *
     * @param value the value
     * @return the tree, without a member that has no value
     * @throws tools.jackson.core.JacksonException when it cannot be written as JSON
     */
    public static JsonNode treeOf(Object value) {
        return JSON.valueToTree(value);
    }

    /**
     * Reads JSON as a tree whose numbers are exact: a decimal keeps every digit and its scale.
     *
     * @param json the JSON
     * @return its tree
     * @throws tools.jackson.core.JacksonException when it is not JSON
     */
    public static JsonNode tree(String json) {
        return JSON.readTree(json);
    }
}
