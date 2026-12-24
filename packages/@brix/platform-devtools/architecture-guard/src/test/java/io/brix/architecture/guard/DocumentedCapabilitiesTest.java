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
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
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

/**
 * The README and the website name only capabilities that exist (standard-link plan, convergence list 45x-9): pages told
 * plugin authors to use a cache, a message queue and a scheduler the SDK never had.
 *
 * <p>A capability is a type whose name ends in {@code Capability} and which a Java or TypeScript source of this
 * repository declares. The changelog tells what is gone, so it is not read. Two pages describe an old API of the front
 * end and wait for their rewrite (the plan's backlog).</p>
 */
class DocumentedCapabilitiesTest {

    private static final Pattern NAME = Pattern.compile("\\b[A-Z][A-Za-z]*Capability\\b");

    /** A declaration outside a comment. */
    private static final Pattern DECLARED = Pattern.compile(
        "(?m)^(?!\\s*(?:\\*|//|/\\*)).*?\\b(?:interface|class)\\s+([A-Z][A-Za-z]*Capability)\\b");

    private static final Set<String> NOT_READ = Set.of("website/docs/migration/changelog.md",
        "website/docs/api/typescript/runtime-sdk-api.md", "website/docs/guides/frontend-development.md");

    private static final Set<String> NO_SOURCES = Set.of("target", "node_modules", "dist", ".git", "docs", "test");

    @Test
    @DisplayName("Every capability the pages name is a type of this repository")
    void everyCapabilityThePagesNameExists() throws IOException {
        Path repository = repository();
        Set<String> declared = new TreeSet<>();
        for (Path source : files(repository.resolve("packages"), ".java", ".ts", ".tsx")) {
            Matcher declaration = DECLARED.matcher(text(source));
            while (declaration.find()) {
                declared.add(declaration.group(1));
            }
        }
        assertTrue(declared.containsAll(Set.of("PersistenceCapability", "HttpCapability")), declared::toString);

        List<Path> pages = new ArrayList<>(files(repository.resolve("website/docs"), ".md"));
        pages.add(repository.resolve("README.md"));
        Map<String, Set<String>> unknown = new TreeMap<>();
        for (Path page : pages) {
            String name = repository.relativize(page).toString().replace('\\', '/');
            if (NOT_READ.contains(name)) {
                continue;
            }
            Matcher named = NAME.matcher(text(page));
            while (named.find()) {
                if (!declared.contains(named.group())) {
                    unknown.computeIfAbsent(name, ignored -> new TreeSet<>()).add(named.group());
                }
            }
        }

        assertEquals(Map.of(), unknown);
    }

    /** The names are ASCII, whatever else a file holds. */
    private static String text(Path file) throws IOException {
        return new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1);
    }

    private static List<Path> files(Path root, String... endings) throws IOException {
        List<Path> found = new ArrayList<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) {
                return !directory.equals(root) && NO_SOURCES.contains(directory.getFileName().toString())
                    ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                for (String ending : endings) {
                    if (file.toString().endsWith(ending)) {
                        found.add(file);
                    }
                }
                return FileVisitResult.CONTINUE;
            }
        });
        return found;
    }

    private static Path repository() {
        for (Path current = Path.of("").toAbsolutePath(); current != null; current = current.getParent()) {
            if (Files.isDirectory(current.resolve("website/docs")) && Files.isDirectory(current.resolve("packages"))) {
                return current;
            }
        }
        throw new IllegalStateException("Cannot locate the repository");
    }
}
