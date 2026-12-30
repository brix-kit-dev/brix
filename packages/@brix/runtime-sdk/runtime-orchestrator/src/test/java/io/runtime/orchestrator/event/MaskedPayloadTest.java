/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.runtime.orchestrator.operational.RuntimeMessageView.Part;

/**
 * An operator sees of a payload only what its schema classes as fit to show, and a gap for the rest (root BRX-RS-HOST-025
 * item 2, SECURITY-009). A gap is written here as {@code <why>}.
 */
class MaskedPayloadTest {

    /** What no operator may see in these tests. */
    private static final String SECRET = "Hanako Yamada";

    private final Map<String, String> schemas = new HashMap<>();

    @ParameterizedTest
    @ValueSource(strings = {"operational", "internal-identifier", "technical-identifier", "pseudonymous-identifier",
        "personal-masked"})
    void aValueOfAClassAnOperatorMaySeeIsShown(String classification) {
        assertEquals("""
            {
              "name": "Hanako Yamada"
            }""", shown("{\"name\":\"" + SECRET + "\"}", "{\"name\":" + classed("string", classification) + "}"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"personal", "personal-contact", "financial", "health", "secret", "credential", "confidential",
        "Operational", "operational ", "a-class-of-tomorrow"})
    @DisplayName("Any other class leaves a gap, also one nobody knows and one that is spelled otherwise")
    void aValueOfAnyOtherClassIsAGap(String classification) {
        assertEquals("""
            {
              "name": <%s>
            }""".formatted(classification),
            shown("{\"name\":\"" + SECRET + "\"}", "{\"name\":" + classed("string", classification) + "}"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " "})
    void aClassOfBlanksIsNone(String classification) {
        assertEquals("""
            {
              "name": <unclassified>
            }""", shown("{\"name\":\"" + SECRET + "\"}", "{\"name\":" + classed("string", classification) + "}"));
    }

    @Test
    void aMemberWithoutAClassIsAGapWhateverItsValueIs() {
        String schema = """
            {"a": {"type": "string"}, "b": {"type": "integer"}, "c": {"type": "boolean"}, "d": {"type": ["string", "null"]},
             "e": {"type": "array", "items": {"type": "string"}}, "f": {"type": "object"}}""";

        assertEquals("""
            {
              "a": <unclassified>,
              "b": <unclassified>,
              "c": <unclassified>,
              "d": <unclassified>,
              "e": <unclassified>,
              "f": <unclassified>
            }""", shown("{\"a\":\"" + SECRET + "\",\"b\":7,\"c\":true,\"d\":null,\"e\":[\"" + SECRET + "\"],\"f\":{\"g\":\""
                + SECRET + "\"}}", schema));
    }

    @Test
    @DisplayName("A member its schema does not name is a gap, and so is its name, which may be the data itself")
    void neitherTheValueNorTheNameOfAMemberTheSchemaDoesNotNameIsShown() {
        assertEquals("""
            {
              "sku": "a-1",
              "*": <unclassified>
            }""", shown("{\"sku\":\"a-1\",\"" + SECRET + "\":\"a-1\"}", "{\"sku\":" + classed("string", "operational") + "}"));
    }

    @Test
    @DisplayName("Each member of an object goes by its own class: a class on the object vouches for none of them")
    void eachMemberOfAnObjectGoesByItsOwnClass() {
        String customer = """
            {"type": "object", %s "properties": {"id": %s, "name": %s, "note": {"type": "string"}}}""";
        String members = "{\"customer\":{\"id\":1,\"name\":\"" + SECRET + "\",\"note\":\"" + SECRET + "\"}}";
        String expected = """
            {
              "customer": {
                "id": 1,
                "name": <personal>,
                "note": <unclassified>
              }
            }""";

        for (String own : List.of("", "\"x-brix-classification\": \"operational\",")) {
            assertEquals(expected, shown(members, "{\"customer\":" + customer.formatted(own,
                classed("integer", "internal-identifier"), classed("string", "personal")) + "}"));
        }
        assertEquals("""
            {
              "customer": <personal>
            }""", shown(members, "{\"customer\":" + customer.formatted("\"x-brix-classification\": \"personal\",",
                classed("integer", "internal-identifier"), classed("string", "operational")) + "}"),
            "a class that is not to be shown covers everything in the object");
    }

    @Test
    @DisplayName("A dictionary is a gap even with a class: its schema does not say what its keys are")
    void anObjectWhoseMembersTheSchemaDoesNotNameIsAGap() {
        assertEquals("""
            {
              "scores": <unclassified>
            }""", shown("{\"scores\":{\"" + SECRET + "\":3}}", """
            {"scores": {"type": "object", "x-brix-classification": "operational",
                        "additionalProperties": {"type": "integer", "x-brix-classification": "operational"}}}"""));
    }

    @Test
    @DisplayName("Where both a member and the schema it refers to have a class, the stricter one counts")
    void theClassOfAReferenceIsTheStricterOfTheTwo() {
        schemas.put("brix://schemas/t/open/1.0.0", root("operational", "{\"id\":" + classed("integer", "operational") + "}"));
        schemas.put("brix://schemas/t/person/1.0.0", root("personal", "{\"id\":" + classed("integer", "operational") + "}"));
        schemas.put("brix://schemas/t/plain/1.0.0", root(null, "{\"id\":" + classed("integer", "operational") + "}"));
        String payload = "{\"a\":{\"id\":1},\"b\":{\"id\":1},\"c\":{\"id\":1},\"d\":{\"id\":1}}";

        assertEquals("""
            {
              "a": {
                "id": 1
              },
              "b": <personal>,
              "c": <health>,
              "d": <personal>
            }""", shown(payload, """
            {"a": {"$ref": "brix://schemas/t/plain/1.0.0"},
             "b": {"$ref": "brix://schemas/t/person/1.0.0", "x-brix-classification": "operational"},
             "c": {"$ref": "brix://schemas/t/open/1.0.0", "x-brix-classification": "health"},
             "d": {"$ref": "brix://schemas/t/person/1.0.0"}}"""));
    }

    @Test
    void anElementHasTheClassOfItsArrayUnlessItHasOneOfItsOwn() {
        String payload = "{\"list\":[\"a-1\",\"a-2\"]}";
        String open = """
            {
              "list": [
                "a-1",
                "a-2"
              ]
            }""";

        assertEquals(open, shown(payload, list("operational", null)));
        assertEquals(open, shown(payload, list(null, "operational")));
        assertEquals("""
            {
              "list": <personal>
            }""", shown(payload, list("operational", "personal")), "one gap, which does not tell how many there are");
        assertEquals("""
            {
              "list": <personal>
            }""", shown(payload, list("personal", "operational")));
        assertEquals("""
            {
              "list": <unclassified>
            }""", shown(payload, list(null, null)));
        assertEquals("""
            {
              "list": <unclassified>
            }""", shown(payload, "{\"list\":{\"type\":\"array\",\"x-brix-classification\":\"operational\"}}"),
            "an array whose elements the schema does not describe");
    }

    @Test
    void theMembersOfAnArraysObjectsGoByTheirOwnClasses() {
        String lines = """
            {"lines": {"type": "array", %s "items":
                {"type": "object", "properties": {"sku": %s, "for": %s, "note": {"type": "string"}}}}}""";
        String expected = """
            {
              "lines": [
                {
                  "sku": "a-1",
                  "for": <personal>
                },
                {
                  "note": <unclassified>
                }
              ]
            }""";

        for (String own : List.of("", "\"x-brix-classification\": \"operational\",")) {
            assertEquals(expected, shown("{\"lines\":[{\"sku\":\"a-1\",\"for\":\"" + SECRET + "\"},{\"note\":\"" + SECRET
                + "\"}]}", lines.formatted(own, classed("string", "operational"), classed("string", "personal"))));
        }
    }

    @Test
    @DisplayName("Numbers keep every digit, strings their escapes, and what is empty stays empty")
    void whatIsShownIsShownAsItIs() {
        assertEquals("""
            {
              "id": 9223372036854775807,
              "price": 10.50,
              "huge": 1234567890123456789012345678901234567890.000000001,
              "text": "\\"<b>\\\\ \\n\\u0000 \uD83D\uDE00 \u202E",
              "none": null,
              "list": [],
              "nested": {}
            }""", shown("""
            {"id":9223372036854775807,"price":10.50,"huge":1234567890123456789012345678901234567890.000000001,
             "text":"\\"<b>\\\\ \\n\\u0000 \\ud83d\\ude00 \\u202e","none":null,"list":[],"nested":{}}""",
            """
            {"id": %1$s, "price": %1$s, "huge": %1$s, "text": %1$s, "none": %1$s,
             "list": {"type": "array", "x-brix-classification": "operational", "items": {"type": "string"}},
             "nested": {"type": "object", "properties": {}}}""".formatted(classed("string", "operational"))));
    }

    @Test
    @DisplayName("A value of another kind than the schema's goes by the rules of its own kind")
    void aValueThatDoesNotKeepItsSchemaShowsNoMore() {
        assertEquals("""
            {
              "sku": <unclassified>
            }""", shown("{\"sku\":{\"name\":\"" + SECRET + "\"}}", "{\"sku\":" + classed("string", "operational") + "}"),
            "an object where a string belongs");
        for (String described : List.of("\"properties\": {\"name\": " + classed("string", "personal") + "}",
                "\"items\": " + classed("string", "personal"),
                "\"type\": \"object\", \"additionalProperties\": " + classed("string", "personal"),
                "\"type\": [\"null\", \"array\"]")) {
            assertEquals("""
                {
                  "customer": <unclassified>
                }""", shown("{\"customer\":\"" + SECRET + "\"}",
                    "{\"customer\":{\"x-brix-classification\":\"operational\"," + described + "}}"),
                "a string where an object or a list belongs whose members have classes of their own");
        }
        assertEquals("<unclassified>", render("\"" + SECRET + "\"", root(null, "{}")), "a payload that is no object");
        assertEquals("<unclassified>", render("\"" + SECRET + "\"", root("operational", "{}")), "and one with a class");
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
        "{\"type\":\"string\",\"x-brix-classification\":\"operational\",\"x-brix-secret\":true}",
        "{\"x-brix-classification\":\"operational\",\"anyOf\":[{\"x-brix-classification\":\"personal\"}]}",
        "{\"type\":\"string\",\"x-brix-classification\":[\"operational\"]}",
        "{\"x-brix-classification\":\"operational\",\"$ref\":\"brix://schemas/t/gone/1.0.0\"}",
        "{\"x-brix-classification\":\"operational\",\"$ref\":\"#/$defs/name\"}",
        "{\"x-brix-classification\":\"operational\",\"$ref\":\"brix://schemas/t/circle/1.0.0\"}",
        "{\"x-brix-classification\":\"operational\",\"$ref\":7}",
        "{\"x-brix-classification\":\"operational\",\"$ref\":\"brix://schemas/t/name/1.0.0\",\"properties\":{}}",
        "{\"x-brix-classification\":\"operational\",\"$ref\":\"brix://schemas/t/odd/1.0.0\"}",
        "true"})
    @DisplayName("A schema this host does not wholly understand vouches for nothing")
    void aSchemaThatIsNotUnderstoodShowsNothing(String member) {
        schemas.put("brix://schemas/t/circle/1.0.0", "{\"$ref\":\"brix://schemas/t/circle/1.0.0\"}");
        schemas.put("brix://schemas/t/name/1.0.0", "{\"type\":\"string\"}");
        schemas.put("brix://schemas/t/odd/1.0.0", "{\"type\":\"string\",\"not\":{}}");

        assertEquals("""
            {
              "name": <unclassified>
            }""", shown("{\"name\":\"" + SECRET + "\"}", "{\"name\":" + member + "}"));
        assertEquals("""
            {
              "names": <unclassified>
            }""", shown("{\"names\":[\"" + SECRET + "\"]}", "{\"names\":{\"type\":\"array\",\"items\":" + member + "}}"));
    }

    @Test
    @DisplayName("Text that looks like a gap is text: only this host makes a gap")
    void aPayloadCannotWriteAGap() {
        List<Part> parts = parts("{\"name\":\"[masked]\",\"key\":\"" + SECRET + "\"}", root(null,
            "{\"name\":" + classed("string", "operational") + ",\"key\":" + classed("string", "credential") + "}"));

        assertEquals(List.of(new Part("{\n  \"name\": \"[masked]\",\n  \"key\": ", null), new Part(null, "credential"),
            new Part("\n}", null)), parts);
        assertFalse(parts.toString().contains("masked]\""), "a payload is written to no log");
    }

    /** What an operator sees of a payload whose schema has these members. */
    private String shown(String payload, String properties) {
        return render(payload, root(null, properties));
    }

    private String render(String payload, String schema) {
        return parts(payload, schema).stream()
            .map(part -> part.masked() == null ? part.text() : "<" + part.masked() + ">")
            .collect(Collectors.joining());
    }

    private List<Part> parts(String payload, String schema) {
        return MaskedPayload.of(MessagePayloads.tree(payload), MessagePayloads.tree(schema),
            reference -> Optional.ofNullable(schemas.get(reference)).map(MessagePayloads::tree));
    }

    private static String classed(String type, String classification) {
        return "{\"type\":\"" + type + "\",\"x-brix-classification\":\"" + classification + "\"}";
    }

    private static String list(String ofTheArray, String ofItsElements) {
        return "{\"list\":{\"type\":\"array\","
            + (ofTheArray == null ? "" : "\"x-brix-classification\":\"" + ofTheArray + "\",") + "\"items\":"
            + (ofItsElements == null ? "{\"type\":\"string\"}" : classed("string", ofItsElements)) + "}}";
    }

    private static String root(String classification, String properties) {
        return "{\"$schema\":\"https://json-schema.org/draft/2020-12/schema\",\"title\":\"MaskedPayloadTest\","
            + (classification == null ? "" : "\"x-brix-classification\": \"" + classification + "\",")
            + "\"type\":\"object\",\"additionalProperties\":false,\"properties\":" + properties + "}";
    }
}
