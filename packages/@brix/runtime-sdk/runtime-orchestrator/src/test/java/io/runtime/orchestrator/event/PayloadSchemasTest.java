/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

/**
 * Each rule of the platform's payload validator (standard-link plan D240; RFC-019 draft MESSAGE-033 item 2).
 */
class PayloadSchemasTest {

    private static final String ORDER = "brix://schemas/test-payloads/order/1.0.0";
    private static final String WHITE_SPACE = "brix://schemas/test-payloads/white-space/1.0.0";
    private static final String VALID = "\"id\":9223372036854775807,\"small\":2147483647,"
        + "\"at\":\"2026-12-10T12:00:00.123456789+09:00\",\"day\":\"2026-12-31\"";

    private final PayloadSchemas.Compiled order = PayloadSchemas.compile(classes(), ORDER);

    @Test
    void aPayloadThatKeepsEveryRuleHasNoViolation() {
        assertEquals(List.of(), violations("{" + VALID + "}"));
        assertEquals(List.of(), violations("{" + VALID + ",\"wide\":-9223372036854775808,\"maybe\":null,"
            + "\"counts\":[0,-1,9223372036854775807],\"price\":10.50,\"line\":{\"quantity\":3}}"));
        assertEquals(List.of(), violations("{" + VALID.replace("9223372036854775807", "1.0") + "}"),
            "1.0 is an integer in JSON Schema");
    }

    @Test
    void aDateTimeCarriesItsOffsetAndADateIsAFullDate() {
        assertEquals(List.of("/at format"), violations("{" + VALID.replace(".123456789+09:00", "") + "}"),
            "a date-time without its offset");
        assertEquals(List.of("/at format"),
            violations("{" + VALID.replace("2026-12-10T12:00:00.123456789+09:00", "not a time") + "}"));
        assertEquals(List.of(), violations("{" + VALID.replace("+09:00", "Z") + "}"));
        assertEquals(List.of("/day format"), violations("{" + VALID.replace("2026-12-31", "2026-02-30") + "}"));
        assertEquals(List.of("/day format"), violations("{" + VALID.replace("2026-12-31", "31/12/2026") + "}"));
    }

    @Test
    void anInt32LiesWithin32BitsAndAnInt64OrUnformattedIntegerWithin64() {
        assertEquals(List.of("/small format"), violations("{" + VALID.replace("2147483647", "2147483648") + "}"));
        assertEquals(List.of("/small format"), violations("{" + VALID.replace("2147483647", "-2147483649") + "}"));
        assertEquals(List.of("/wide format"), violations("{" + VALID + ",\"wide\":9223372036854775808}"));
        assertEquals(List.of("/id format"),
            violations("{" + VALID.replace("9223372036854775807", "9223372036854775808") + "}"),
            "an integer without a format is an int64, as the contract generator types it");
        assertEquals(List.of("/id format"),
            violations("{" + VALID.replace("9223372036854775807", "-9223372036854775809") + "}"));
        assertEquals(List.of("/maybe format"), violations("{" + VALID + ",\"maybe\":9223372036854775808}"),
            "a nullable integer too");
        assertEquals(List.of("/counts/1 format"), violations("{" + VALID + ",\"counts\":[1,9223372036854775808]}"),
            "an array's integers too");
        assertEquals(List.of("/line/quantity format"),
            violations("{" + VALID + ",\"line\":{\"quantity\":9223372036854775808}}"),
            "a schema that another one refers to keeps the rule");
        assertEquals(List.of("/id type"), violations("{" + VALID.replace("9223372036854775807", "1.5") + "}"));
    }

    @Test
    void aNullTheSchemaDoesNotAllowAnExtraMemberAndAMissingOneAreViolations() {
        assertEquals(List.of("/id type"), violations("{" + VALID.replace("9223372036854775807", "null") + "}"));
        assertEquals(List.of("(root) additionalProperties"), violations("{" + VALID + ",\"secretKey\":1}"),
            "the extra member's name is the payload's, so it is not named");
        assertEquals(List.of("/at required"),
            violations("{" + VALID.replace(",\"at\":\"2026-12-10T12:00:00.123456789+09:00\"", "") + "}"),
            "the missing member's name is the schema's");
        assertEquals(List.of("/line/quantity required"), violations("{" + VALID + ",\"line\":{}}"));
    }

    @Test
    void otherKeywordsMeanWhatJsonSchemaSays() {
        assertEquals(List.of(), violations("{" + VALID + ",\"code\":\"a12\"}"), "pattern is not anchored");
        assertEquals(List.of(), violations("{" + VALID + ",\"code\":\"7𠀀𠀁\"}"),
            "maxLength counts code points: three, of five UTF-16 units");
        assertEquals(List.of("/code maxLength"), violations("{" + VALID + ",\"code\":\"1234\"}"));
        assertEquals(List.of("/code pattern"), violations("{" + VALID + ",\"code\":\"abc\"}"));
    }

    @Test
    void aPatternReadsWhiteSpaceAsEcma262DoesAsJsonSchemaSays() {
        // Convergence list point 45k-4c: \s is ECMA-262's WhiteSpace and LineTerminator, not Java's six ASCII
        // characters, so a pattern means here what it means to the console and to any other JSON Schema validator.
        PayloadSchemas.Compiled spaced = PayloadSchemas.compile(classes(), WHITE_SPACE);
        IntStream whiteSpace = IntStream.concat(IntStream.of(0x9, 0xb, 0xc, 0xfeff, 0x20, 0xa0, 0x1680, 0x202f,
            0x205f, 0x3000, 0xa, 0xd, 0x2028, 0x2029), IntStream.rangeClosed(0x2000, 0x200a));
        List<String> misread = new ArrayList<>();
        whiteSpace.filter(point -> !spaced.violations(space(point)).isEmpty())
            .forEach(point -> misread.add(Integer.toHexString(point) + " is white space"));
        IntStream.of(0x85, 0x180e, 0x200b, 0x1c, 0x61).filter(point -> spaced.violations(space(point)).isEmpty())
            .forEach(point -> misread.add(Integer.toHexString(point) + " is not"));
        assertEquals(List.of(), misread);

        // \S and \s in a class read alike; an escaped backslash before an s is a backslash and an s.
        List<PayloadSchemas.Violation> found = spaced.violations(tree(
            "{\"name\":\"\\u3000\\u00a0\",\"word\":\"a\\u3000b\",\"literal\":\"\\\\s\"}"));
        assertEquals(java.util.Set.of(new PayloadSchemas.Violation("/name", "pattern"),
            new PayloadSchemas.Violation("/word", "pattern")), java.util.Set.copyOf(found));
        assertEquals(2, found.size(), found.toString());
        assertEquals(List.of(), spaced.violations(tree(
            "{\"name\":\"a\\u3000\",\"word\":\"ab\",\"literal\":\"\\\\s\"}")));
    }

    @Test
    void aViolationNamesWhereAndWhichRuleNeverAValue() {
        String secret = "9876";
        List<PayloadSchemas.Violation> found = order.violations(tree("{" + VALID + ",\"code\":\"" + secret + "\","
            + "\"secretKey\":\"" + secret + "\"}"));

        assertEquals(java.util.Set.of(new PayloadSchemas.Violation("/code", "maxLength"),
            new PayloadSchemas.Violation("", "additionalProperties")), java.util.Set.copyOf(found));
        assertEquals(2, found.size(), found.toString());
        assertFalse(found.toString().contains(secret), found.toString());
        assertFalse(found.toString().contains("secretKey"), found.toString());
    }

    @Test
    void aMemberNameTheSchemaDoesNotDeclareIsTheConstantStarNeverTheName() {
        // A map's keys are the payload's data: a patient's name or a phone number may be one (D240).
        PayloadSchemas.Compiled dictionary = PayloadSchemas.compile(classes(), tree("""
            {"type":"object","properties":{
               "scores":{"type":"object","additionalProperties":{"type":"integer","maximum":3}},
               "notes":{"type":"object","patternProperties":{"^n":{"type":"string","maxLength":2}}}}}
            """));

        List<PayloadSchemas.Violation> found = dictionary.violations(tree(
            "{\"scores\":{\"PATIENT-ZHANG\":5,\"13800138000\":4},\"notes\":{\"nPATIENT\":\"abc\"}}"));
        assertEquals(java.util.Set.of(new PayloadSchemas.Violation("/scores/*", "maximum"),
            new PayloadSchemas.Violation("/notes/*", "maxLength")), java.util.Set.copyOf(found));
        assertFalse(found.toString().contains("PATIENT") || found.toString().contains("13800138000"), found.toString());

        // An array's index and a name the schema declares, also in a schema it refers to, stay.
        assertEquals(List.of("/counts/1 type"), violations("{" + VALID + ",\"counts\":[1,\"x\"]}"));
        assertEquals(List.of("/line/quantity type"), violations("{" + VALID + ",\"line\":{\"quantity\":\"x\"}}"));
    }

    @Test
    void aReferenceThatLeadsNowhereStopsTheSchemaFromCompilingNotAnEvent() {
        // D239: the library resolves a $ref only when a payload reaches it, so the compile follows every one itself.
        java.util.function.Function<String, String> refusal = ref -> assertThrows(IllegalArgumentException.class,
            () -> PayloadSchemas.compile(classes(), tree("{\"$id\":\"brix://schemas/test-payloads/x/1.0.0\","
                + "\"type\":\"object\",\"properties\":{\"line\":{\"$ref\":\"" + ref + "\"}}}"))).getMessage();

        assertTrue(refusal.apply("brix://schemas/test-payloads/absent/1.0.0").endsWith(
            "it refers to brix://schemas/test-payloads/absent/1.0.0, which is not on the class path"));
        assertTrue(refusal.apply("../unparsable/1.0.0").endsWith(
            "the schema brix://schemas/test-payloads/unparsable/1.0.0 is not JSON"));
        assertTrue(refusal.apply("brix://schemas/test-payloads/bad-pattern/1.0.0").contains("PatternSyntaxException"));
        assertTrue(refusal.apply("https://example.invalid/line.json").endsWith(
            "which is not a brix://schemas/... reference"));
        assertTrue(refusal.apply("#/$defs/absent").endsWith(
            "it refers to brix://schemas/test-payloads/x/1.0.0#/$defs/absent, which its document does not hold"));

        // The control: a relative reference and one into its own document compile and check what they name.
        PayloadSchemas.Compiled relative = PayloadSchemas.compile(classes(), tree("{\"$id\":"
            + "\"brix://schemas/test-payloads/x/1.0.0\",\"type\":\"object\",\"$defs\":{\"n\":{\"maximum\":2}},"
            + "\"properties\":{\"line\":{\"$ref\":\"../line/1.0.0\"},\"n\":{\"$ref\":\"#/$defs/n\"}}}"));
        assertEquals(java.util.Set.of(new PayloadSchemas.Violation("/line/quantity", "required"),
            new PayloadSchemas.Violation("/n", "maximum")),
            java.util.Set.copyOf(relative.violations(tree("{\"line\":{},\"n\":3}"))));
    }

    @Test
    void anXBrixKeywordIsAnAnnotationThatChangesNothingAndIsNotLogged() {
        ListAppender<ILoggingEvent> logged = listen();
        try {
            PayloadSchemas.Compiled annotated = PayloadSchemas.compile(classes(), tree("""
                {"$schema":"https://json-schema.org/draft/2020-12/schema",
                 "type":"object","properties":{"code":{"type":"string","maxLength":2,
                   "x-brix-classification":"personal","x-brix-anything":{"maxLength":0}}}}
                """));
            assertEquals(List.of(), annotated.violations(tree("{\"code\":\"12\"}")));
            assertEquals(List.of(new PayloadSchemas.Violation("/code", "maxLength")),
                annotated.violations(tree("{\"code\":\"123\"}")));
            assertEquals(List.of(), logged.list.stream().map(ILoggingEvent::getFormattedMessage).toList());

            // The control: a keyword that is not x-brix-* is still the library's to report.
            PayloadSchemas.compile(classes(), tree("{\"type\":\"object\",\"x-other\":1}"));
            assertTrue(logged.list.stream().anyMatch(event -> event.getLevel() == Level.WARN
                && event.getFormattedMessage().contains("x-other")), "the appender hears the library");
        } finally {
            ((Logger) LoggerFactory.getLogger("com.networknt.schema")).detachAppender(logged);
        }
    }

    @Test
    void aReferenceThatNamesNoSchemaOrASchemaThatDoesNotCompileIsRefused() {
        IllegalArgumentException missing = assertThrows(IllegalArgumentException.class,
            () -> PayloadSchemas.compile(classes(), "brix://schemas/test-payloads/absent/1.0.0"));
        assertTrue(missing.getMessage().contains("META-INF/brix/schemas/test-payloads/absent/1.0.0.json"),
            missing.getMessage());
        assertThrows(IllegalArgumentException.class, () -> PayloadSchemas.compile(classes(), "urn:not-brix"));
        assertThrows(IllegalArgumentException.class,
            () -> PayloadSchemas.compile(classes(), "brix://schemas/test-payloads/unparsable/1.0.0"));
        assertThrows(IllegalArgumentException.class,
            () -> PayloadSchemas.compile(classes(), "brix://schemas/test-payloads/bad-pattern/1.0.0"));
        IllegalArgumentException draft07 = assertThrows(IllegalArgumentException.class,
            () -> PayloadSchemas.compile(classes(), "brix://schemas/test-payloads/draft-07/1.0.0"));
        assertTrue(draft07.getMessage().contains("draft-07"), "only 2020-12: " + draft07.getMessage());
    }

    @Test
    void aSchemaWithoutDollarSchemaIsRead2020Twelve() {
        PayloadSchemas.Compiled plain = PayloadSchemas.compile(classes(), tree(
            "{\"type\":\"object\",\"properties\":{\"n\":{\"type\":\"integer\",\"format\":\"int32\"}}}"));

        assertEquals(List.of(new PayloadSchemas.Violation("/n", "format")),
            plain.violations(tree("{\"n\":2147483648}")));
    }

    private List<String> violations(String payload) {
        return order.violations(tree(payload)).stream().map(PayloadSchemas.Violation::toString).toList();
    }

    private static JsonNode space(int point) {
        return tree("{\"space\":\"\\u%04x\"}".formatted(point));
    }

    private static JsonNode tree(String json) {
        return MessagePayloads.tree(json);
    }

    private static ClassLoader classes() {
        return PayloadSchemasTest.class.getClassLoader();
    }

    private static ListAppender<ILoggingEvent> listen() {
        ListAppender<ILoggingEvent> logged = new ListAppender<>();
        logged.start();
        ((Logger) LoggerFactory.getLogger("com.networknt.schema")).addAppender(logged);
        return logged;
    }
}
