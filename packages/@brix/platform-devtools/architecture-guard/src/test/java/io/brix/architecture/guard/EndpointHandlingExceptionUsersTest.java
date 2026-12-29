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

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * This repository's main code names the deprecated {@code EndpointHandlingException} only where it has to until the
 * class goes (standard-link plan queue item 39, 39f, D262, D264). A handler's expected failure is a
 * {@code BrixException} whose code declares its category, and the runtime answers it by that category (root
 * BRX-RS-MANIFEST-021, BRX-RS-ERROR-018, BRX-RS-ERROR-019).
 *
 * <p>Two main sources name it: the class itself and the runtime's answer to it, which keeps the status its thrower
 * gives. They stay until 4.0.0 removes the class (root BRX-RS-CAP-022, BRX-RS-CAP-023). The list only shrinks. Test
 * code may name the class: the runtime's tests answer the exception.</p>
 *
 * <p>The check reads every {@code src/main/java} source of the repository without its comments and strings, like
 * {@link RepositoryGuardProfilesTest}; build output, dependencies and hidden directories hold none. A source names a
 * class when the class's simple name stands in its code as a word, as it does in an import, a qualified name and a
 * plain use.</p>
 */
class EndpointHandlingExceptionUsersTest {

    private static final String RUNTIME = "packages/@brix/runtime-sdk/";

    /** The main sources that name {@code EndpointHandlingException}. */
    private static final Set<String> NAME_THE_EXCEPTION = Set.of(
        RUNTIME + "runtime-sdk-api/src/main/java/io/runtime/sdk/plugin/EndpointHandlingException.java",
        RUNTIME + "runtime-orchestrator/src/main/java/io/runtime/orchestrator/endpoint/EndpointFailures.java");

    private static final Set<String> NOT_SOURCES = Set.of("target", "node_modules");

    @Test
    @DisplayName("Only the class and the runtime's answer to it name EndpointHandlingException")
    void onlyTheClassAndTheRuntimesAnswerNameTheException() {
        assertEquals(new TreeSet<>(NAME_THE_EXCEPTION),
            mainSourcesNaming(RepositoryGuardProfilesTest.repositoryRoot(), "EndpointHandlingException"),
            "EndpointHandlingException is deprecated for removal in 4.0.0 (D264): a handler throws a BrixException "
                + "whose ErrorCode declares its category, and the runtime answers it by that category (root "
                + "BRX-RS-MANIFEST-021, BRX-RS-ERROR-019; see the Endpoints guide). Only the class and the runtime's "
                + "answer to it name it; take a source that stops naming it off this list, which only shrinks");
    }

    @Test
    @DisplayName("A main source names a class in its code; comments, strings, longer names and other sources do not")
    void aMainSourceNamesAClassInItsCode(@TempDir Path repository) throws IOException {
        String main = "plugins/rooms/rooms-server/src/main/java/io/brix/app/rooms/";
        write(repository, main + "Imports.java", "package io.brix.app.rooms;\n\n"
            + "import io.runtime.sdk.plugin.EndpointHandlingException;\n\nclass Imports {\n}\n");
        write(repository, main + "Qualifies.java", "package io.brix.app.rooms;\n\nclass Qualifies {\n"
            + "    void refuse() {\n"
            + "        throw new io.runtime.sdk.plugin.EndpointHandlingException(409, \"x\", \"y\");\n"
            + "    }\n}\n");
        write(repository, main + "Mentions.java", "package io.brix.app.rooms;\n\n"
            + "/** Once threw {@code EndpointHandlingException}. */\nclass Mentions {\n"
            + "    // EndpointHandlingException\n    /* EndpointHandlingException */\n"
            + "    static final String WHY = \"EndpointHandlingException\";\n}\n");
        write(repository, main + "Longer.java", "package io.brix.app.rooms;\n\n"
            + "class Longer extends RoomEndpointHandlingExceptionMapper {\n}\n");
        String others = "import io.runtime.sdk.plugin.EndpointHandlingException;\n\nclass Other {\n}\n";
        write(repository, "plugins/rooms/rooms-server/src/test/java/io/brix/app/rooms/Other.java", others);
        write(repository, "plugins/rooms/rooms-server/target/src/main/java/Other.java", others);
        write(repository, "node_modules/rooms/src/main/java/Other.java", others);
        write(repository, ".history/src/main/java/Other.java", others);

        assertEquals(new TreeSet<>(Set.of(main + "Imports.java", main + "Qualifies.java")),
            mainSourcesNaming(repository, "EndpointHandlingException"));
    }

    /** The {@code src/main/java} sources under {@code repository} whose code names {@code simpleName}, by path. */
    private static Set<String> mainSourcesNaming(Path repository, String simpleName) {
        Pattern word = Pattern.compile("\\b" + Pattern.quote(simpleName) + "\\b");
        Set<String> naming = new TreeSet<>();
        try {
            Files.walkFileTree(repository, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) {
                    String name = directory.getFileName().toString();
                    return !directory.equals(repository) && (name.startsWith(".") || NOT_SOURCES.contains(name))
                        ? FileVisitResult.SKIP_SUBTREE
                        : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                    String path = repository.relativize(file).toString().replace('\\', '/');
                    if (path.endsWith(".java") && ("/" + path).contains("/src/main/java/") && word.matcher(
                            RepositoryGuardProfilesTest.withoutComments(Files.readString(file, StandardCharsets.UTF_8)))
                        .find()) {
                        naming.add(path);
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException unreadable) {
            throw new UncheckedIOException(unreadable);
        }
        return naming;
    }

    private static void write(Path repository, String path, String content) throws IOException {
        Path file = repository.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }
}
