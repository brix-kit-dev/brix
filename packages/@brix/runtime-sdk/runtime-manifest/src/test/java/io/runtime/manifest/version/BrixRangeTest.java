/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.runtime.manifest.version;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import io.runtime.manifest.validation.PluginManifestSchema;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Versions and ranges as the official vectors have them (root BRX-RS-CAP-007 to CAP-010; standard-link plan point
 * 45h-2, D301). The same file tests the manifests' JSON Schemas and the scaffold.
 */
class BrixRangeTest {

    private static final JsonNode VECTORS = vectors();

    @Test
    void theManifestsSchemaHasTheSameSyntax() throws IOException {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(PluginManifestSchema.RESOURCE)) {
            JsonNode schema = JsonMapper.builder().build().readTree(in);

            assertThat(schema.at("/definitions/semver/pattern").stringValue()).isEqualTo("^" + SemVer.SYNTAX + "$");
            assertThat(schema.at("/definitions/range/pattern").stringValue())
                .isEqualTo("^(?:" + BrixRange.SYNTAX + ")$");
        }
    }

    @TestFactory
    Stream<DynamicTest> aVersionIsWrittenAsSemanticVersioningWritesIt() {
        List<DynamicTest> tests = new ArrayList<>();
        for (String version : texts("/versions/valid")) {
            tests.add(DynamicTest.dynamicTest("[" + version + "]", () -> {
                assertThat(SemVer.isVersion(version)).isTrue();
                // Build metadata says nothing about precedence, so it is not kept.
                assertThat(SemVer.parse(version)).hasToString(version.replaceFirst("\\+.*", ""));
            }));
        }
        for (String text : texts("/versions/malformed")) {
            tests.add(DynamicTest.dynamicTest("[" + text + "] is none", () -> {
                assertThat(SemVer.isVersion(text)).isFalse();
                assertThatThrownBy(() -> SemVer.parse(text)).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("'" + text + "' is no version");
            }));
        }
        return tests.stream();
    }

    @Test
    void noTextIsNoVersionAndNoRange() {
        assertThat(SemVer.isVersion(null)).isFalse();
        assertThatThrownBy(() -> SemVer.parse(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> BrixRange.parse(null)).isInstanceOf(IllegalArgumentException.class);
        assertThat(BrixRange.parse(">=1.0.0 <2.0.0").contains((String) null)).isFalse();
    }

    /** A message's version is what its sender wrote; thousands of labels would overflow the stack of a match. */
    @Test
    void aTextOfThousandsOfLabelsIsNoVersion() {
        String text = "1.1.0-" + "a.".repeat(50_000) + "a";

        assertThat(SemVer.isVersion(text)).isFalse();
        assertThat(BrixRange.parse(">=1.0.0 <2.0.0").contains(text)).isFalse();
    }

    @Test
    void versionsAreOrderedByPrecedence() {
        List<SemVer> ascending = texts("/versions/ascending").stream().map(SemVer::parse).toList();

        for (int i = 0; i < ascending.size(); i++) {
            for (int j = 0; j < ascending.size(); j++) {
                assertThat(Integer.signum(ascending.get(i).compareTo(ascending.get(j))))
                    .as(ascending.get(i) + " and " + ascending.get(j)).isEqualTo(Integer.compare(i, j));
                assertThat(ascending.get(i).equals(ascending.get(j))).isEqualTo(i == j);
            }
        }
    }

    @TestFactory
    Stream<DynamicTest> aRangeTakesTheVersionsBetweenItsBounds() {
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonNode vector : VECTORS.at("/ranges/valid")) {
            String range = vector.get("range").stringValue();
            for (JsonNode version : vector.get("contains")) {
                tests.add(DynamicTest.dynamicTest(range + " takes " + version.stringValue(), () ->
                    assertThat(BrixRange.parse(range).contains(version.stringValue())).isTrue()));
            }
            for (JsonNode version : vector.get("excludes")) {
                tests.add(DynamicTest.dynamicTest(range + " does not take " + version.stringValue(), () ->
                    assertThat(BrixRange.parse(range).contains(version.stringValue())).isFalse()));
            }
            tests.add(DynamicTest.dynamicTest(range + " takes no text that is no version", () ->
                assertThat(texts("/versions/malformed")).noneMatch(BrixRange.parse(range)::contains)));
        }
        return tests.stream();
    }

    @TestFactory
    Stream<DynamicTest> aTextThatIsNoRangeIsRefused() {
        return texts("/ranges/malformed").stream().map(text -> DynamicTest.dynamicTest("[" + text + "]", () ->
            assertThatThrownBy(() -> BrixRange.parse(text)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("'" + text + "' is no Brix Range v1")));
    }

    @TestFactory
    Stream<DynamicTest> aRangeNoVersionFitsIsRefused() {
        return texts("/ranges/empty").stream().map(text -> DynamicTest.dynamicTest("[" + text + "]", () ->
            assertThatThrownBy(() -> BrixRange.parse(text)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("lower bound is not below its upper bound")));
    }

    /** What a provider of a major version takes, whose range no manifest writes. */
    @Test
    void theReleasesOfAMajorVersionAreARangeOfTheirOwn() {
        BrixRange releases = BrixRange.releasesOf(1);

        assertThat(releases).isEqualTo(BrixRange.parse(">=1.0.0 <2.0.0")).hasToString(">=1.0.0 <2.0.0");
        assertThat(Stream.of("1.0.0", "1.0.1", "1.10.0")).allMatch(releases::contains);
        assertThat(Stream.of("0.9.9", "2.0.0", "1.1.0-rc.1", "2.0.0-rc.1", "1.0")).noneMatch(releases::contains);
        assertThat(BrixRange.releasesOf(999999999).contains("999999999.1.0")).isTrue();
    }

    private static List<String> texts(String pointer) {
        List<String> texts = new ArrayList<>();
        VECTORS.at(pointer).forEach(text -> texts.add(text.stringValue()));
        assertThat(texts).as(pointer).isNotEmpty();
        return texts;
    }

    private static JsonNode vectors() {
        try {
            return JsonMapper.builder().build().readTree(Files.readAllBytes(
                Path.of("../../platform-devtools/schemas/brix-range.v1.vectors.json")));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
