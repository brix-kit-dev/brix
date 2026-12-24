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
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.SAXException;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * Every plugin and operational module of this repository runs the guard profile of its moduleKind (standard-link plan
 * queue item 25, 25c, D196, D197, D200).
 *
 * <p>The kind comes from metadata only (root BRX-RS-MANIFEST-009): a plugin's {@code plugin-manifest.yaml} lists each
 * of its modules with its moduleKind in {@code modules[]} (MANIFEST-001), and an operational module ships
 * {@code platform-operational.yaml} with {@code moduleKind: platform-operational} (HOST-014). A manifest entry names a
 * module of this repository, a module has one kind, and a module with main classes under a plugin root
 * ({@link ArchitectureLayers#PLUGIN_ROOTS}) is listed as plugin-api, plugin-core or plugin-server. The kinds
 * shared-contract, ui-web and ui-mobile have no guard profile, so their entries name no module here.</p>
 *
 * <p>Each module has a test under {@code src/test/java} that imports its own classes with {@link ModuleClasses}, is
 * neither {@code @Disabled} nor {@code @ArchIgnore}d and calls a profile of its kind; no test of the module calls the
 * profile of another kind, while {@link BrixArchitectureRules#commonsProfile()} may come on top. The check reads the
 * sources without comments, like the contract locks' scan (D115); the tests themselves run as usual. Test resources,
 * build output, hidden directories and templates hold no module.</p>
 *
 * <p>What the bytecode rules do not see is checked here too (25d, D202). An api module's pom and its parent poms
 * declare no dependency but the L2A contract {@code io.brix:runtime-sdk-api} outside test scope (MANIFEST-006): what an
 * api declares reaches every plugin that compiles against it, an annotation on a type argument included. An api or
 * core module ships no ServiceLoader registration and no Spring auto-configuration or factories in its main resources:
 * a plugin's server publishes its one provider (MANIFEST-011), and its api and core wire nothing into a container.
 * Of the server and operational modules only the four of {@link #PUT_TOGETHER_BY_SPRING} register with Spring; the
 * profile refuses it in a plugin outside the platform (point 45x-10, D377).</p>
 */
class RepositoryGuardProfilesTest {

    private static final String MANIFEST = "src/main/resources/META-INF/brix/plugin-manifest.yaml";

    private static final String DESCRIPTOR = "src/main/resources/META-INF/brix/platform-operational.yaml";

    private static final String OPERATIONAL = "platform-operational";

    /** The profiles a module of each kind may run, at least one of them (D197). */
    private static final Map<String, List<String>> PROFILES = new TreeMap<>(Map.of(
        "plugin-api", List.of("pluginApiProfile"),
        "plugin-core", List.of("pluginProfile"),
        "plugin-server", List.of("pluginProfile"),
        OPERATIONAL, List.of("operationalProfile")));

    /** The kinds of a plugin manifest's entries that have a guard profile. */
    private static final Set<String> PLUGIN_KINDS = Set.of("plugin-api", "plugin-core", "plugin-server");

    /** The plugin roots as package names: {@code io.brix.app} for {@code io.brix.app..}. */
    private static final List<String> PLUGIN_ROOTS = Arrays.stream(ArchitectureLayers.PLUGIN_ROOTS)
        .map(root -> root.substring(0, root.length() - "..".length())).toList();

    /** Build output, packages and a module's own sources hold no module. Hidden directories neither. */
    private static final Set<String> NOT_MODULES = Set.of("target", "node_modules", "src");

    private static final Pattern ANALYZE_CLASSES = Pattern.compile("@(?:[\\w.]+\\.)?AnalyzeClasses\\s*\\(([^)]*)\\)");

    /** The module's own classes and nothing else: no packages, no other locations. */
    private static final Pattern MODULE_CLASSES = Pattern.compile(
        "\\s*locations\\s*=\\s*\\{?\\s*(?:io\\.brix\\.architecture\\.guard\\.)?ModuleClasses\\.class\\s*\\}?\\s*");

    private static final Pattern DISABLED = Pattern.compile("@(?:[\\w.]+\\.)?(?:Disabled|ArchIgnore)\\b");

    private static final Pattern PACKAGE = Pattern.compile("\\bpackage\\s+([\\w.]+)\\s*;");

    private static final String TEST = "src/test/java/fixture/ArchitectureTest.java";

    /** The only dependency an api module declares outside test scope (D202). */
    private static final String CONTRACT = "io.brix:runtime-sdk-api";

    /** Where a module registers with ServiceLoader or Spring, under {@code src/main/resources} (D202). */
    private static final List<String> REGISTRATIONS =
        List.of("META-INF/services", "META-INF/spring.factories", "META-INF/spring");

    /**
     * The platform's plugins that Spring Boot still puts together, until they move to the plugin SPI (exemption
     * EX-2026-009). The profile lets every module under {@code io.brix.platform} register, so this list, which only
     * shrinks, keeps another one from joining them.
     */
    private static final List<String> PUT_TOGETHER_BY_SPRING = List.of("io.brix.platform:platform-audit-server",
        "io.brix.platform:platform-auth", "io.brix.platform:platform-identity", "io.brix.platform:platform-tenant");

    @Test
    @DisplayName("Every plugin and operational module of this repository runs the guard profile of its moduleKind")
    void everyPluginAndOperationalModuleRunsTheProfileOfItsKind() {
        Path repository = repositoryRoot();
        Scan scan = scan(repository);
        assertEquals(PROFILES.keySet(), Set.copyOf(scan.kinds().values()),
            () -> "The scan of " + repository + " finds no module of some moduleKind: it looks in the wrong place");
        assertTrue(scan.problems().isEmpty(), () -> "Every plugin and operational module runs the guard profile of its "
            + "moduleKind, which its plugin's plugin-manifest.yaml or its platform-operational.yaml names "
            + "(standard-link plan queue item 25, D196, D197). A module with main classes under a plugin root is "
            + "listed by a manifest. Give each module a test under src/test/java like\n\n"
            + "    @AnalyzeClasses(locations = ModuleClasses.class)\n"
            + "    class ArchitectureTest {\n\n"
            + "        @ArchTest\n"
            + "        static final ArchTests PROFILE = BrixArchitectureRules.pluginProfile();\n"
            + "    }\n\n"
            + "with pluginApiProfile() for plugin-api, pluginProfile() for plugin-core and plugin-server, and "
            + "operationalProfile() for platform-operational (see the Testing guide):\n  "
            + String.join("\n  ", scan.problems()));
    }

    @Test
    @DisplayName("Every api module of this repository depends on nothing but the L2A contract outside test scope")
    void everyApiModuleDependsOnlyOnTheContract() {
        Scan scan = scan(repositoryRoot());
        assertTrue(scan.dependencies().isEmpty(), () -> "An api module (moduleKind plugin-api) declares no dependency "
            + "but " + CONTRACT + " outside test scope, in its pom or a parent pom (root BRX-RS-MANIFEST-006, "
            + "standard-link plan queue item 25, D202): whatever it declares reaches every plugin that compiles "
            + "against it. Move the dependency to the core or server module, or to test scope:\n  "
            + String.join("\n  ", scan.dependencies()));
    }

    @Test
    @DisplayName("No api or core module of this repository registers with ServiceLoader or Spring")
    void noApiOrCoreModuleRegistersWithServiceLoaderOrSpring() {
        Scan scan = scan(repositoryRoot());
        assertTrue(scan.registrations().isEmpty(), () -> "An api or core module ships no ServiceLoader registration "
            + "(META-INF/services) and no Spring auto-configuration or factories (META-INF/spring.factories, "
            + "META-INF/spring) in src/main/resources (root BRX-RS-MANIFEST-006, MANIFEST-007, MANIFEST-011, "
            + "standard-link plan queue item 25, D202): the plugin's server module publishes its one provider. Move "
            + "the file to the server module:\n  " + String.join("\n  ", scan.registrations()));
    }

    @Test
    @DisplayName("Of the server and operational modules only the platform's four plugins register with Spring")
    void onlyThePlatformsFourPluginsRegisterWithSpring() {
        assertEquals(PUT_TOGETHER_BY_SPRING, scan(repositoryRoot()).registeredWithSpring(), () -> "A plugin or "
            + "operational module is put together by the runtime, not by Spring Boot (root BRX-RS-MANIFEST-016): bind "
            + "its handlers in configure(). A module that no longer registers leaves the list");
    }

    @Test
    @DisplayName("A plugin module has a test that imports its own classes and runs the profile of its kind")
    void aPluginModuleRunsTheProfileOfItsKind(@TempDir Path repository) throws IOException {
        Path api = module(repository, "plugins/booking/booking-api");
        Path core = module(repository, "plugins/booking/booking-core");
        Path server = module(repository, "plugins/booking/booking-server");
        manifest(server, "booking-api as plugin-api", "booking-core as plugin-core", "booking-server as plugin-server");
        test(core, "@Disabled\n" + guardTest("pluginProfile"));
        test(server, guardTest("pluginProfile")
            .replace("locations = ModuleClasses.class", "packages = \"io.brix.app.booking\""));

        assertEquals(List.of(
                missing("plugins/booking/booking-api", "plugin-api"),
                missing("plugins/booking/booking-core", "plugin-core"),
                missing("plugins/booking/booking-server", "plugin-server")),
            scan(repository).problems());

        test(api, guardTest("pluginApiProfile"));
        test(core, guardTest("pluginProfile"));
        test(server, guardTest("pluginProfile"));
        Scan scan = scan(repository);
        assertEquals(List.of(), scan.problems());
        assertEquals(Map.of("plugins/booking/booking-api", "plugin-api", "plugins/booking/booking-core", "plugin-core",
            "plugins/booking/booking-server", "plugin-server"), scan.kinds());
    }

    @Test
    @DisplayName("No test of a module calls the profile of another kind; the commons profile may come on top")
    void aTestThatCallsTheProfileOfAnotherKindFails(@TempDir Path repository) throws IOException {
        Path api = module(repository, "plugins/rooms/rooms-api");
        Path core = module(repository, "plugins/rooms/rooms-core");
        Path server = module(repository, "plugins/rooms/rooms-server");
        manifest(server, "rooms-api as plugin-api", "rooms-core as plugin-core", "rooms-server as plugin-server");
        test(api, guardTest("pluginProfile"));
        test(core, guardTest("pluginProfile", "commonsProfile"));
        test(server, guardTest("pluginProfile", "pluginApiProfile"));

        assertEquals(List.of(
                missing("plugins/rooms/rooms-api", "plugin-api"),
                foreign("plugins/rooms/rooms-api", "plugin-api", "pluginProfile"),
                foreign("plugins/rooms/rooms-server", "plugin-server", "pluginApiProfile")),
            scan(repository).problems());
    }

    @Test
    @DisplayName("platform-operational.yaml makes a module operational, and it runs the operational profile")
    void theOperationalDescriptorNamesAnOperationalModule(@TempDir Path repository) throws IOException {
        Path admin = module(repository, "platform/admin");
        write(admin.resolve(DESCRIPTOR), "moduleKind: platform-operational\nmetadata:\n  id: admin\n");
        test(admin, guardTest("operationalProfile"));
        Path console = module(repository, "platform/console");
        write(console.resolve(DESCRIPTOR), "moduleKind: platform-operational\n");
        test(console, guardTest("pluginProfile"));
        write(module(repository, "platform/jobs").resolve(DESCRIPTOR), "moduleKind: plugin-core\n");

        Scan scan = scan(repository);
        assertEquals(List.of(
                missing("platform/console", OPERATIONAL),
                foreign("platform/console", OPERATIONAL, "pluginProfile"),
                "platform/jobs/" + DESCRIPTOR + ": moduleKind is plugin-core, not platform-operational (HOST-014)"),
            scan.problems());
        assertEquals(Map.of("platform/admin", OPERATIONAL, "platform/console", OPERATIONAL), scan.kinds());
    }

    @Test
    @DisplayName("A module with main classes under a plugin root is listed by a manifest as api, core or server")
    void aModuleWithMainClassesUnderAPluginRootIsListed(@TempDir Path repository) throws IOException {
        Path core = module(repository, "plugins/rooms/rooms-core");
        mainClass(core, "io.brix.app.rooms.core.Room");
        mainClass(module(repository, "plugins/rooms/rooms-web"), "io.brix.enterprise.app.rooms.web.RoomsPage");
        Path server = module(repository, "plugins/rooms/rooms-server");
        manifest(server, "rooms-server as plugin-server", "rooms-web as ui-web");
        test(server, guardTest("pluginProfile"));
        mainClass(module(repository, "platform/clock"), "io.brix.platform.clock.Clock");
        mainClass(module(repository, "samples/lookalike"), "io.brix.samplesextra.Lookalike");

        assertEquals(List.of(
                unlisted("plugins/rooms/rooms-core", "io.brix.app.rooms.core"),
                unlisted("plugins/rooms/rooms-web", "io.brix.enterprise.app.rooms.web")),
            scan(repository).problems());

        manifest(server, "rooms-server as plugin-server", "rooms-core as plugin-core", "rooms-web as ui-web");
        test(core, guardTest("pluginProfile"));
        assertEquals(List.of(unlisted("plugins/rooms/rooms-web", "io.brix.enterprise.app.rooms.web")),
            scan(repository).problems());
    }

    @Test
    @DisplayName("A manifest entry names a module of the repository, and a module has one kind")
    void aManifestEntryNamesAModuleOfTheRepositoryWithOneKind(@TempDir Path repository) throws IOException {
        Path rooms = module(repository, "plugins/rooms/rooms-server");
        test(rooms, guardTest("pluginProfile"));
        manifest(rooms, "rooms-server as plugin-server", "rooms-api as plugin-api",
            "rooms-contract as shared-contract");
        manifest(module(repository, "plugins/beds/beds-server"), "rooms-server as plugin-core");

        assertEquals(List.of(
                "plugins/rooms/rooms-server/" + MANIFEST + ": lists io.brix.app:rooms-api as plugin-api, but no module "
                    + "of this repository has these coordinates",
                "plugins/rooms/rooms-server: named with two moduleKinds, plugin-core by plugins/beds/beds-server/"
                    + MANIFEST + " and plugin-server by plugins/rooms/rooms-server/" + MANIFEST),
            scan(repository).problems());
    }

    @Test
    @DisplayName("Comments and strings neither run a profile nor disable a test")
    void commentsAndStringsDoNotCount(@TempDir Path repository) throws IOException {
        Path api = module(repository, "plugins/rooms/rooms-api");
        Path core = module(repository, "plugins/rooms/rooms-core");
        manifest(core, "rooms-api as plugin-api", "rooms-core as plugin-core");
        test(api, "@AnalyzeClasses(locations = ModuleClasses.class)\nclass ArchitectureTest {\n"
            + "    // @ArchTest static final ArchTests API = BrixArchitectureRules.pluginApiProfile();\n"
            + "    /* @ArchTest static final ArchTests OLD = BrixArchitectureRules.pluginApiProfile(); */\n"
            + "    static final String WHY = \"BrixArchitectureRules.pluginApiProfile()\";\n}\n");
        test(core, "/** Never {@code @Disabled} // nor {@code @ArchIgnore}. */\n" + guardTest("pluginProfile")
            .replace("{\n", "{\n    static final String WHY = \"not @ArchIgnore'd, not // @Disabled\";\n"
                + "    char c = '\"';\n"));

        assertEquals(List.of(missing("plugins/rooms/rooms-api", "plugin-api")), scan(repository).problems());
    }

    @Test
    @DisplayName("Test resources, build output, packages, hidden directories and templates hold no module")
    void testResourcesBuildOutputHiddenDirectoriesAndTemplatesHoldNoModule(@TempDir Path repository)
            throws IOException {
        Path api = module(repository, "plugins/rooms/rooms-api");
        write(api.resolve("src/test/resources/META-INF/brix/plugin-manifest.yaml"),
            manifestText("rooms-api as plugin-api"));
        mainClass(module(repository, "plugins/rooms/rooms-api/src/test/resources/projects/fixture"),
            "io.brix.app.fixture.Fixture");
        for (String elsewhere : List.of("plugins/rooms/rooms-api/target/generated", "ui/node_modules/some-package",
                ".worktrees/other/plugins/rooms-core")) {
            mainClass(module(repository, elsewhere), "io.brix.app.rooms.Elsewhere");
        }
        Path template = repository.resolve("templates/plugin-core");
        mainClass(template, "io.brix.app.template.Template");
        write(template.resolve(MANIFEST), manifestText("template-core as plugin-core"));

        Scan scan = scan(repository);
        assertEquals(List.of(), scan.problems());
        assertEquals(Map.of(), scan.kinds());
    }

    @Test
    @DisplayName("An api module and its parent poms declare nothing but the L2A contract outside test scope")
    void anApiModuleDependsOnlyOnTheContract(@TempDir Path repository) throws IOException {
        pom(repository, "plugins/rooms", null,
            dependencies("org.projectlombok:lombok:provided", "org.junit.jupiter:junit-jupiter:test"));
        pom(repository, "plugins/rooms/rooms-api", "io.brix.app:rooms",
            dependencies(CONTRACT, "jakarta.validation:jakarta.validation-api",
                "io.brix:runtime-contract-generator:test")
                + "<profiles><profile><id>docs</id>" + dependencies("io.swagger.core.v3:swagger-annotations:runtime")
                + "</profile></profiles>");
        pom(repository, "plugins/rooms/rooms-core", "io.brix.app:rooms",
            dependencies("io.brix.app:rooms-api", CONTRACT, "jakarta.persistence:jakarta.persistence-api"));
        manifest(pom(repository, "plugins/rooms/rooms-server", "io.brix.app:rooms", ""),
            "rooms-api as plugin-api", "rooms-core as plugin-core", "rooms-server as plugin-server");
        Path beds = pom(repository, "plugins/beds-api", "org.example:outside-parent",
            dependencies(CONTRACT + ":provided"));
        manifest(beds, "beds-api as plugin-api");

        assertEquals(List.of(
                "plugins/beds-api (plugin-api): inherits from org.example:outside-parent, which is no module of this "
                    + "repository, so what it inherits cannot be checked",
                "plugins/rooms/rooms-api (plugin-api): depends on io.swagger.core.v3:swagger-annotations (runtime), "
                    + "declared by its pom",
                "plugins/rooms/rooms-api (plugin-api): depends on jakarta.validation:jakarta.validation-api (compile), "
                    + "declared by its pom",
                "plugins/rooms/rooms-api (plugin-api): depends on org.projectlombok:lombok (provided), declared by the "
                    + "parent pom plugins/rooms"),
            scan(repository).dependencies());
    }

    @Test
    @DisplayName("An api or core module registers nothing with ServiceLoader or Spring; a server module may")
    void anApiOrCoreModuleRegistersNothing(@TempDir Path repository) throws IOException {
        Path api = module(repository, "plugins/rooms/rooms-api");
        Path core = module(repository, "plugins/rooms/rooms-core");
        Path server = module(repository, "plugins/rooms/rooms-server");
        manifest(server, "rooms-api as plugin-api", "rooms-core as plugin-core", "rooms-server as plugin-server");
        String plugin = "META-INF/services/io.runtime.sdk.plugin.BrixPlugin";
        String autoConfiguration = "META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports";
        write(api.resolve("src/main/resources/" + plugin), "fixture.RoomsPlugin\n");
        write(api.resolve("src/test/resources/" + plugin), "fixture.TestPlugin\n");
        write(core.resolve("src/main/resources/" + autoConfiguration), "fixture.RoomsConfiguration\n");
        write(core.resolve("src/main/resources/META-INF/spring.factories"),
            "org.springframework.context.ApplicationContextInitializer=fixture.RoomsInitializer\n");
        write(core.resolve("src/main/resources/META-INF/spring-configuration-metadata.json"), "{}\n");
        write(server.resolve("src/main/resources/" + plugin), "fixture.RoomsPlugin\n");
        write(server.resolve("src/main/resources/" + autoConfiguration), "fixture.RoomsServerConfiguration\n");

        assertEquals(List.of(
                "plugins/rooms/rooms-api (plugin-api): ships src/main/resources/" + plugin,
                "plugins/rooms/rooms-core (plugin-core): ships src/main/resources/META-INF/spring.factories",
                "plugins/rooms/rooms-core (plugin-core): ships src/main/resources/" + autoConfiguration),
            scan(repository).registrations());
        assertEquals(List.of("io.brix.app:rooms-server"), scan(repository).registeredWithSpring());
    }

    /**
     * The kind of each module the metadata names, by path, and what is wrong, sorted: with the guard profiles, with an
     * api module's dependencies and with an api or core module's registrations. Then the coordinates of the server and
     * operational modules that register with Spring.
     */
    private record Scan(Map<String, String> kinds, List<String> problems, List<String> dependencies,
            List<String> registrations, List<String> registeredWithSpring) {
    }

    /** A Maven module: its directory, {@code groupId:artifactId}, its parent's (or null), its non-test dependencies. */
    private record Module(Path directory, String coordinates, String parent, List<String> dependencies) {
    }

    private static Scan scan(Path repository) {
        Map<String, Module> modules = modules(repository);
        Map<String, List<String>> byCoordinates = new TreeMap<>();
        modules.forEach((path, module) ->
            byCoordinates.computeIfAbsent(module.coordinates(), coordinates -> new ArrayList<>()).add(path));
        List<String> problems = new ArrayList<>();
        Map<String, Map<String, String>> named = new TreeMap<>(); // module -> kind -> the file that names it
        for (Map.Entry<String, Module> module : modules.entrySet()) {
            Path manifest = module.getValue().directory().resolve(MANIFEST);
            if (Files.isRegularFile(manifest)) {
                String source = path(repository, manifest);
                if (!(yaml(manifest).get("modules") instanceof List<?> entries)) {
                    problems.add(source + ": no modules[] list");
                    continue;
                }
                for (Object entry : entries) {
                    Map<?, ?> fields = entry instanceof Map<?, ?> map ? map : Map.of();
                    if (!(fields.get("moduleKind") instanceof String kind) || !PLUGIN_KINDS.contains(kind)) {
                        continue; // shared-contract, ui-web and ui-mobile have no guard profile
                    }
                    String coordinates = fields.get("groupId") + ":" + fields.get("artifactId");
                    List<String> found = byCoordinates.getOrDefault(coordinates, List.of());
                    if (found.isEmpty()) {
                        problems.add(source + ": lists " + coordinates + " as " + kind
                            + ", but no module of this repository has these coordinates");
                    }
                    found.forEach(path -> named.computeIfAbsent(path, any -> new TreeMap<>()).put(kind, source));
                }
            }
        }
        for (Map.Entry<String, Module> module : modules.entrySet()) {
            Path descriptor = module.getValue().directory().resolve(DESCRIPTOR);
            if (Files.isRegularFile(descriptor)) {
                Object kind = yaml(descriptor).get("moduleKind");
                if (OPERATIONAL.equals(kind)) {
                    named.computeIfAbsent(module.getKey(), any -> new TreeMap<>())
                        .put(OPERATIONAL, path(repository, descriptor));
                } else {
                    problems.add(path(repository, descriptor) + ": moduleKind is " + kind + ", not " + OPERATIONAL
                        + " (HOST-014)");
                }
            }
        }
        Map<String, String> kinds = new TreeMap<>();
        named.forEach((path, sources) -> {
            if (sources.size() == 1) {
                kinds.put(path, sources.keySet().iterator().next());
            } else {
                problems.add(path + ": named with two moduleKinds, " + sources.entrySet().stream()
                    .map(source -> source.getKey() + " by " + source.getValue()).collect(Collectors.joining(" and ")));
            }
        });
        modules.forEach((path, module) -> {
            if (!named.containsKey(path)) {
                packages(module.directory()).stream().filter(RepositoryGuardProfilesTest::underAPluginRoot).findFirst()
                    .ifPresent(pluginPackage -> problems.add(unlisted(path, pluginPackage)));
            }
        });
        kinds.forEach((path, kind) -> problems.addAll(profileProblems(path, modules.get(path).directory(), kind)));
        List<String> dependencies = new ArrayList<>();
        List<String> registrations = new ArrayList<>();
        List<String> registeredWithSpring = new ArrayList<>();
        kinds.forEach((path, kind) -> {
            if (kind.equals("plugin-api")) {
                dependencies.addAll(dependencyProblems(path, modules, byCoordinates));
            }
            Module module = modules.get(path);
            List<String> shipped = registrationProblems(path, module.directory(), kind);
            if (kind.equals("plugin-api") || kind.equals("plugin-core")) {
                registrations.addAll(shipped);
            } else if (shipped.stream().anyMatch(file -> file.contains("/META-INF/spring"))) {
                registeredWithSpring.add(module.coordinates());
            }
        });
        Collections.sort(problems);
        Collections.sort(dependencies);
        Collections.sort(registrations);
        Collections.sort(registeredWithSpring);
        return new Scan(kinds, problems, dependencies, registrations, registeredWithSpring);
    }

    /** What an api module's pom and its parent poms declare outside test scope beyond the L2A contract (D202). */
    private static List<String> dependencyProblems(String path, Map<String, Module> modules,
            Map<String, List<String>> byCoordinates) {
        List<String> problems = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        String declarer = path;
        while (declarer != null && seen.add(declarer)) {
            Module pom = modules.get(declarer);
            String by = declarer.equals(path) ? "its pom" : "the parent pom " + declarer;
            for (String dependency : pom.dependencies()) {
                if (!dependency.startsWith(CONTRACT + " ")) {
                    problems.add(path + " (plugin-api): depends on " + dependency + ", declared by " + by);
                }
            }
            declarer = null;
            if (pom.parent() != null) {
                List<String> parents = byCoordinates.getOrDefault(pom.parent(), List.of());
                if (parents.isEmpty()) {
                    problems.add(path + " (plugin-api): inherits from " + pom.parent() + ", which is no module of this "
                        + "repository, so what it inherits cannot be checked");
                } else {
                    declarer = parents.get(0);
                }
            }
        }
        return problems;
    }

    /** The ServiceLoader registrations and Spring auto-configuration or factories a module ships. */
    private static List<String> registrationProblems(String path, Path module, String kind) {
        Path resources = module.resolve("src/main/resources");
        List<String> problems = new ArrayList<>();
        for (String registration : REGISTRATIONS) {
            Path place = resources.resolve(registration);
            for (Path file : Files.isRegularFile(place) ? List.of(place) : files(place, "")) {
                problems.add(path + " (" + kind + "): ships " + path(module, file));
            }
        }
        return problems;
    }

    /** What is wrong with the tests of a module of the given kind. */
    private static List<String> profileProblems(String path, Path module, String kind) {
        List<String> own = PROFILES.get(kind);
        Set<String> others = PROFILES.values().stream().flatMap(List::stream).filter(profile -> !own.contains(profile))
            .collect(Collectors.toCollection(TreeSet::new));
        List<String> problems = new ArrayList<>();
        boolean runs = false;
        for (Path test : files(module.resolve("src/test/java"), ".java")) {
            String code = withoutComments(read(test));
            runs |= importsModuleClasses(code) && !DISABLED.matcher(code).find()
                && own.stream().anyMatch(profile -> calls(code, profile));
            for (String other : others) {
                if (calls(code, other)) {
                    problems.add(path + " (" + kind + "): " + path(module, test) + " calls " + other
                        + "(), the profile of another moduleKind");
                }
            }
        }
        if (!runs) {
            problems.add(missing(path, kind));
        }
        return problems;
    }

    private static String missing(String path, String kind) {
        return path + " (" + kind + "): no test under src/test/java imports with @AnalyzeClasses(locations = "
            + "ModuleClasses.class), calls " + PROFILES.get(kind).stream().map(profile -> profile + "()")
            .collect(Collectors.joining(" or ")) + " and is neither @Disabled nor @ArchIgnore'd";
    }

    private static String foreign(String path, String kind, String profile) {
        return path + " (" + kind + "): " + TEST + " calls " + profile + "(), the profile of another moduleKind";
    }

    private static String unlisted(String path, String pluginPackage) {
        return path + ": main classes in " + pluginPackage + ", under a plugin root, but no plugin-manifest.yaml lists "
            + "the module as plugin-api, plugin-core or plugin-server and it has no platform-operational.yaml";
    }

    private static boolean importsModuleClasses(String code) {
        Matcher annotation = ANALYZE_CLASSES.matcher(code);
        while (annotation.find()) {
            if (MODULE_CLASSES.matcher(annotation.group(1)).matches()) {
                return true;
            }
        }
        return false;
    }

    private static boolean calls(String code, String profile) {
        return Pattern.compile("\\b" + profile + "\\s*\\(\\s*\\)").matcher(code).find();
    }

    private static boolean underAPluginRoot(String packageName) {
        return PLUGIN_ROOTS.stream().anyMatch(root -> packageName.equals(root) || packageName.startsWith(root + "."));
    }

    /** The packages of the module's main sources, sorted. */
    private static Set<String> packages(Path module) {
        Set<String> packages = new TreeSet<>();
        for (Path source : files(module.resolve("src/main/java"), ".java")) {
            Matcher declaration = PACKAGE.matcher(withoutComments(read(source)));
            if (declaration.find()) {
                packages.add(declaration.group(1));
            }
        }
        return packages;
    }

    /**
     * The source with every comment replaced by a space and every string, text block and character literal emptied,
     * so that neither a commented-out annotation or call nor one quoted in a string counts.
     */
    static String withoutComments(String source) {
        StringBuilder code = new StringBuilder(source.length());
        int at = 0;
        while (at < source.length()) {
            char c = source.charAt(at);
            if (source.startsWith("\"\"\"", at)) {
                int end = source.indexOf("\"\"\"", at + 3);
                at = end < 0 ? source.length() : end + 3;
                code.append("\"\"");
            } else if (c == '"' || c == '\'') {
                int end = at + 1;
                while (end < source.length() && source.charAt(end) != c && source.charAt(end) != '\n') {
                    end += source.charAt(end) == '\\' ? 2 : 1;
                }
                at = Math.min(end + 1, source.length());
                code.append(c).append(c);
            } else if (source.startsWith("//", at)) {
                int end = source.indexOf('\n', at);
                at = end < 0 ? source.length() : end;
                code.append(' ');
            } else if (source.startsWith("/*", at)) {
                int end = source.indexOf("*/", at + 2);
                at = end < 0 ? source.length() : end + 2;
                code.append(' ');
            } else {
                code.append(c);
                at++;
            }
        }
        return code.toString();
    }

    /** Every Maven module under {@code repository}, by path. */
    private static Map<String, Module> modules(Path repository) {
        Map<String, Module> modules = new TreeMap<>();
        try {
            Files.walkFileTree(repository, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) {
                    String name = directory.getFileName().toString();
                    if (!directory.equals(repository) && (name.startsWith(".") || NOT_MODULES.contains(name))) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    Path pom = directory.resolve("pom.xml");
                    if (Files.isRegularFile(pom)) {
                        modules.put(path(repository, directory), parse(directory));
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException unreadable) {
            throw new UncheckedIOException(unreadable);
        }
        return modules;
    }

    /**
     * The module in {@code directory}: {@code groupId:artifactId}, the group inherited from the parent when the pom
     * names none, its parent's coordinates and the dependencies it declares outside test scope, its profiles' included.
     */
    private static Module parse(Path directory) {
        Path pom = directory.resolve("pom.xml");
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            Element project = factory.newDocumentBuilder().parse(pom.toFile()).getDocumentElement();
            Element parent = child(project, "parent");
            String groupId = text(project, "groupId");
            if (groupId == null && parent != null) {
                groupId = text(parent, "groupId");
            }
            List<String> dependencies = new ArrayList<>(nonTestDependencies(child(project, "dependencies")));
            for (Element profile : children(child(project, "profiles"), "profile")) {
                dependencies.addAll(nonTestDependencies(child(profile, "dependencies")));
            }
            return new Module(directory, groupId + ":" + text(project, "artifactId"),
                parent == null ? null : text(parent, "groupId") + ":" + text(parent, "artifactId"), dependencies);
        } catch (ParserConfigurationException | SAXException | IOException unreadable) {
            throw new IllegalStateException("Cannot read " + pom, unreadable);
        }
    }

    /** The dependencies outside test scope, each as {@code groupId:artifactId (scope)}. */
    private static List<String> nonTestDependencies(Element dependencies) {
        List<String> found = new ArrayList<>();
        for (Element dependency : children(dependencies, "dependency")) {
            String scope = text(dependency, "scope");
            if (!"test".equals(scope)) {
                found.add(text(dependency, "groupId") + ":" + text(dependency, "artifactId") + " ("
                    + (scope == null ? "compile" : scope) + ")");
            }
        }
        return found;
    }

    private static List<Element> children(Element parent, String name) {
        List<Element> children = new ArrayList<>();
        for (Node node = parent == null ? null : parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && name.equals(element.getTagName())) {
                children.add(element);
            }
        }
        return children;
    }

    private static Element child(Element parent, String name) {
        List<Element> children = children(parent, name);
        return children.isEmpty() ? null : children.get(0);
    }

    private static String text(Element parent, String name) {
        Element element = child(parent, name);
        return element == null ? null : element.getTextContent().trim();
    }

    private static Map<?, ?> yaml(Path file) {
        Object document = new Yaml(new SafeConstructor(new LoaderOptions())).load(read(file));
        return document instanceof Map<?, ?> map ? map : Map.of();
    }

    /** The files under {@code root} whose names end with {@code suffix}, sorted. */
    private static List<Path> files(Path root, String suffix) {
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        try (Stream<Path> walk = Files.walk(root)) {
            return walk.filter(file -> Files.isRegularFile(file) && file.toString().endsWith(suffix)).sorted()
                .toList();
        } catch (IOException unreadable) {
            throw new UncheckedIOException(unreadable);
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException unreadable) {
            throw new UncheckedIOException(unreadable);
        }
    }

    private static String path(Path from, Path to) {
        String path = from.relativize(to).toString().replace('\\', '/');
        return path.isEmpty() ? "." : path;
    }

    static Path repositoryRoot() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null) {
            if (Files.exists(current.resolve("pom.xml"))
                    && Files.exists(current.resolve("packages/@brix/platform-devtools/architecture-guard"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("Cannot locate the repository root above " + Path.of("").toAbsolutePath());
    }

    // Fixtures

    /** A module whose pom inherits the group {@code io.brix.app} and is named after the last part of its path. */
    private static Path module(Path repository, String path) throws IOException {
        Path module = repository.resolve(path);
        write(module.resolve("pom.xml"), "<project xmlns=\"http://maven.apache.org/POM/4.0.0\"><modelVersion>4.0.0"
            + "</modelVersion><parent><groupId>io.brix.app</groupId><artifactId>plugins</artifactId><version>1.0.0"
            + "</version></parent><artifactId>" + module.getFileName() + "</artifactId></project>\n");
        return module;
    }

    /**
     * A module of group {@code io.brix.app} named after the last part of its path, with the given parent
     * ({@code groupId:artifactId}, or null) and the given XML after its artifactId.
     */
    private static Path pom(Path repository, String path, String parent, String body) throws IOException {
        Path module = repository.resolve(path);
        String[] coordinates = parent == null ? null : parent.split(":");
        write(module.resolve("pom.xml"), "<project xmlns=\"http://maven.apache.org/POM/4.0.0\"><modelVersion>4.0.0"
            + "</modelVersion>" + (parent == null ? "" : "<parent><groupId>" + coordinates[0] + "</groupId><artifactId>"
            + coordinates[1] + "</artifactId><version>1.0.0</version></parent>") + "<groupId>io.brix.app</groupId>"
            + "<artifactId>" + module.getFileName() + "</artifactId>" + body + "</project>\n");
        return module;
    }

    /** A {@code <dependencies>} element, each dependency {@code groupId:artifactId[:scope]}. */
    private static String dependencies(String... dependencies) {
        StringBuilder xml = new StringBuilder("<dependencies>");
        for (String dependency : dependencies) {
            String[] parts = dependency.split(":");
            xml.append("<dependency><groupId>").append(parts[0]).append("</groupId><artifactId>").append(parts[1])
                .append("</artifactId><version>1.0.0</version>")
                .append(parts.length > 2 ? "<scope>" + parts[2] + "</scope>" : "").append("</dependency>");
        }
        return xml.append("</dependencies>").toString();
    }

    /** The plugin manifest of a module, each entry {@code "<artifactId> as <moduleKind>"} in group io.brix.app. */
    private static void manifest(Path module, String... entries) throws IOException {
        write(module.resolve(MANIFEST), manifestText(entries));
    }

    private static String manifestText(String... entries) {
        StringBuilder yaml = new StringBuilder("apiVersion: brix.io/v1\nkind: Plugin\nmodules:\n");
        for (String entry : entries) {
            String[] parts = entry.split(" as ");
            yaml.append("  - groupId: io.brix.app\n    artifactId: ").append(parts[0])
                .append("\n    version: 1.0.0\n    moduleKind: ").append(parts[1]).append('\n');
        }
        return yaml.toString();
    }

    /** A guard test class that imports the module's classes and runs the given profiles. */
    private static String guardTest(String... profiles) {
        StringBuilder test =
            new StringBuilder("@AnalyzeClasses(locations = ModuleClasses.class)\nclass ArchitectureTest {\n");
        for (String profile : profiles) {
            test.append("\n    @ArchTest\n    static final ArchTests ").append(profile.toUpperCase())
                .append(" = BrixArchitectureRules.").append(profile).append("();\n");
        }
        return test.append("}\n").toString();
    }

    private static void test(Path module, String source) throws IOException {
        write(module.resolve(TEST), "package fixture;\n\n" + source);
    }

    private static void mainClass(Path module, String className) throws IOException {
        int dot = className.lastIndexOf('.');
        write(module.resolve("src/main/java/" + className.replace('.', '/') + ".java"),
            "package " + className.substring(0, dot) + ";\n\npublic final class " + className.substring(dot + 1)
                + " {\n}\n");
    }

    private static void write(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }
}
