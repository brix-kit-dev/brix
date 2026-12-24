/*
 * Copyright 2026 Brix Authors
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
package io.brix.architecture.guard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * Something in this repository reads each setting that an example on the pages gives a host (standard-link plan,
 * convergence list 45x-11). The deployment guide set up Kafka, Redis and files with names nothing reads: a host made
 * after it carried no message, and nobody was told.
 *
 * <p>An example that sets something under {@code brix} is a host's. What Spring Boot reads in it is not judged here.
 * The changelog tells what is gone, so it is not read.</p>
 */
class DocumentedSettingsTest {

    private static final Pattern EXAMPLE = Pattern.compile("(?ms)^[ \\t]*```(\\w+)[^\\n]*\\n(.*?)^[ \\t]*```");

    /** A line of a properties file, or of the properties a test gives its host. */
    private static final Pattern PROPERTY = Pattern.compile("(?m)^\\s*\"?(brix\\.[\\w.\\[\\]-]+)=");

    private static final Set<String> SPRING_BOOT = Set.of("spring", "server", "management", "logging");

    private static final Pattern BINDS = Pattern.compile("@ConfigurationProperties\\((?:prefix = )?\"([\\w.-]+)\"\\)");

    @Test
    @DisplayName("Something reads every setting that the pages' examples give a host")
    void everySettingThePagesShowIsRead() throws IOException {
        Path repository = DocumentedCapabilitiesTest.repository();
        List<String> sources = new ArrayList<>();
        for (Path source : DocumentedCapabilitiesTest.files(repository.resolve("packages"), ".java")) {
            sources.add(DocumentedCapabilitiesTest.text(source));
        }
        Map<String, Set<String>> unread = new TreeMap<>();
        Set<String> read = new TreeSet<>();
        for (Path page : DocumentedCapabilitiesTest.files(repository.resolve("website/docs"), ".md")) {
            if (page.endsWith("migration/changelog.md")) {
                continue;
            }
            for (String setting : settings(new String(Files.readAllBytes(page), StandardCharsets.UTF_8))) {
                if (sources.stream().anyMatch(source -> binds(source, setting) || asksFor(source, setting))) {
                    read.add(setting);
                } else {
                    unread.computeIfAbsent(repository.relativize(page).toString(), any -> new TreeSet<>()).add(setting);
                }
            }
        }

        assertEquals(Map.of(), unread);
        assertTrue(read.containsAll(Set.of("brix.outbox.relay.enabled", "brix.infra.kafka.bootstrap-servers")),
            read::toString);
    }

    private static Set<String> settings(String page) {
        Set<String> settings = new TreeSet<>();
        Matcher example = EXAMPLE.matcher(page);
        while (example.find()) {
            Matcher property = PROPERTY.matcher(example.group(2));
            while (property.find()) {
                settings.add(property.group(1).replaceAll("\\[\\d+]", ""));
            }
            if (example.group(1).startsWith("y")) {
                for (Object document : new Yaml(new SafeConstructor(new LoaderOptions())).loadAll(example.group(2))) {
                    Set<String> names = new TreeSet<>();
                    collect(document, "", names);
                    if (names.stream().anyMatch(name -> name.startsWith("brix."))) {
                        names.removeIf(name -> SPRING_BOOT.contains(name.split("\\.")[0]));
                        settings.addAll(names);
                    }
                }
            }
        }
        return settings;
    }

    private static void collect(Object value, String name, Set<String> names) {
        if (value instanceof Map<?, ?> settings) {
            settings.forEach((key, below) -> collect(below, name.isEmpty() ? "" + key : name + "." + key, names));
        } else {
            names.add(name);
        }
    }

    /** Whether a class in the source binds a prefix of the setting and has a property for each name after it. */
    private static boolean binds(String source, String setting) {
        Matcher bound = BINDS.matcher(source);
        while (bound.find()) {
            String prefix = bound.group(1) + ".";
            if (setting.startsWith(prefix) && has(source, setting.substring(prefix.length()))) {
                return true;
            }
        }
        return false;
    }

    /** A map takes any name. */
    private static boolean has(String source, String names) {
        for (String name : names.split("\\.")) {
            StringBuilder property = new StringBuilder();
            for (String word : name.split("-")) {
                property.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
            }
            Matcher getter = Pattern.compile("public (\\S+).* (?:get|is)" + property + "\\(\\)").matcher(source);
            if (!getter.find()) {
                return false;
            }
            if (getter.group(1).startsWith("Map<")) {
                return true;
            }
        }
        return true;
    }

    /** Whether the source names the setting itself, in a condition or a placeholder. */
    private static boolean asksFor(String source, String setting) {
        int last = setting.lastIndexOf('.');
        String condition = "prefix = \"" + setting.substring(0, last) + "\", name = \"" + setting.substring(last + 1);
        return source.contains('"' + setting + '"') || source.contains("${" + setting) || source.contains(condition);
    }
}
