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
package io.runtime.manifest.loader;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

import io.runtime.manifest.model.PluginManifest;
import io.runtime.manifest.validation.ManifestValidationException;
import io.runtime.manifest.validation.PluginManifestSchema;

/**
 * Standard-link queue item 17 (D152, D153): the loader takes only what the plugin manifest's JSON Schema allows, in
 * every host. Each vector below changes one thing in a manifest that has one declaration of each kind, and the loader
 * must refuse it and name the field. A query or command declaration takes only its own fields (root
 * BRX-RS-MANIFEST-025); earlier names are gone; a plugin declares no {@code internalContracts.requires} and leaves out
 * no section (MANIFEST-001). The manifests in this repository are the valid vectors.
 */
class PluginManifestVectorsTest {

    private static final YAMLMapper YAML = YAMLMapper.builder().build();
    private static final Pattern PATH_STEP = Pattern.compile("([A-Za-z]+)(?:\\[(\\d+)])?");

    /** One declaration of each kind the schema has. Each vector changes exactly one thing in it. */
    private static final String BASE = """
        apiVersion: brix.io/v1
        kind: Plugin
        metadata:
          pluginId: sample-plugin
          name: sample-plugin
          version: 1.0.0
          vendor: Brix
          license: Apache-2.0
        runtime:
          compiledAgainst: 3.2.0
          supportedRange: ">=3.2.0 <4.0.0"
        modules:
          - groupId: io.brix
            artifactId: sample-plugin-server
            version: 1.0.0
            moduleKind: plugin-server
        endpoints:
          provides:
            - endpointId: sample-plugin.status.v1
              transport: http
              method: GET
              path: /api/sample-plugin/v1/status
              request:
                schemaRef: brix://schemas/sample-plugin/status-request/1.0.0
              response:
                schemaRef: brix://schemas/sample-plugin/status-response/1.0.0
              handlerId: sample-plugin.status.v1
              authentication:
                mode: required
                policyRef: tenant-actor
              authorization:
                permissions: [sample-plugin:read]
                decision: all
                resourcePolicyRef: granted-scope
              tenantContext:
                mode: required
                sourcePolicyRef: authenticated-tenant
              timeout:
                policyRef: endpoint-default
              idempotency:
                mode: not-applicable
        capabilities:
          required:
            - id: io.runtime.sdk.capability.PersistenceCapability
              version: ">=3.2.0 <4.0.0"
            - id: io.runtime.sdk.capability.QueryCapability
              version: ">=3.3.0 <4.0.0"
            - id: io.runtime.sdk.capability.CommandCapability
              version: ">=3.3.0 <4.0.0"
          optional: []
        queries:
          provides:
            - queryType: sample-plugin.find-thing
              request:
                schemaRef: brix://schemas/sample-plugin/find-thing-request/1.0.0
              response:
                schemaRef: brix://schemas/sample-plugin/thing/1.0.0
              handlerId: sample-plugin.find-thing.v1
              scopePolicyRef: query-caller-tenant
              accessPolicyRef: declared-consumers
              timeoutPolicyRef: query-interactive
              concurrencyPolicyRef: query-standard
          consumes:
            - queryType: other-plugin.find-other
              versionRange: ">=1.0.0 <2.0.0"
              required: false
              timeoutPolicyRef: query-interactive
              retryPolicyRef: query-no-retry
        commands:
          provides:
            - commandType: sample-plugin.reserve-stock
              request:
                schemaRef: brix://schemas/sample-plugin/reserve-stock/1.0.0
              handlerId: sample-plugin.reserve-stock.v1
              scopePolicyRef: platform
              accessPolicyRef: platform
              timeoutPolicyRef: command-standard
              concurrencyPolicyRef: partition-serial
              retryPolicyRef: command-transient-retry
              idempotencyPolicyRef: command-key
          consumes:
            - commandType: other-plugin.ship-order
              versionRange: ">=1.0.0 <2.0.0"
              required: true
        events:
          publishes:
            - eventType: SampleThingChanged
              schemaRef: brix://schemas/sample-plugin/thing-changed/1.0.0
              version: 1.0.0
              reliability: STANDARD
          subscribes:
            - subscriptionId: other-thing-projection
              eventType: OtherThingChanged
              schemaRange: ">=1.0.0 <2.0.0"
              handlerId: sample-plugin.other-thing-projection.v1
              scopePolicyRef: event-envelope
              publisherPolicyRef: other-plugin-owner
              timeoutPolicyRef: event-standard
              concurrencyPolicyRef: partition-serial
              retryPolicyRef: event-standard
              idempotencyPolicyRef: persistent-inbox
        tasks:
          provides:
            - taskId: sample-plugin.heartbeat
              handlerId: sample-plugin.heartbeat.v1
              scopePolicyRef: task-platform
              executionIdentityPolicyRef: plugin-service
              triggerPolicyRef: every:PT1H
              timeoutPolicyRef: task-standard
              concurrencyPolicyRef: task-no-overlap
              retryPolicyRef: task-no-retry
              idempotencyPolicyRef: task-trigger
        internalContracts:
          provides:
            - contractId: sample-plugin.administration
              contractType: io.example.SampleAdministration
              contractVersion: 1.0.0
              providerId: sample-plugin.internal
              owner: sample-plugin
        externalServices:
          - id: keys
            baseUrlRef: keys
            authPolicyRef: none
            timeoutPolicyRef: external-default
            retryPolicyRef: external-no-retry
            concurrencyPolicyRef: external-standard
        data:
          storageId: sample_plugin
          migrationLocation: db/migration/sample-plugin
          outbox: sample_plugin_outbox
          inbox: sample_plugin_inbox
          custodialWrites:
            - table: sys_platform_audit_log
              custodian: runtime.tenant-policy-audit
              operations: [INSERT]
              columns: [action, trace_id, writer]
              actions: [LOGIN_TENANT_DISCOVERY]
              recordSchemaRef: brix://schemas/platform-audit/policy-use-record/1.0.0
        permissions:
          - id: sample-plugin:read
            name: Read things
            grants:
              - role: MEMBER
                scope: TENANT
        config:
          - key: sample-plugin.page-size
            type: integer
            default: 20
            sensitivity: internal
        ui:
          web:
            enabled: false
        """;

    /** Where each class of the manifest model sits in {@link #BASE}, and the part of the schema that describes it. */
    private static final List<Section> SECTIONS = List.of(
        new Section("", PluginManifest.class, ""),
        new Section("metadata", PluginManifest.Metadata.class, "/definitions/metadata"),
        new Section("runtime", PluginManifest.Runtime.class, "/definitions/runtime"),
        new Section("modules[0]", PluginManifest.Module.class, "/definitions/module"),
        new Section("endpoints", PluginManifest.EndpointSection.class, "/properties/endpoints"),
        new Section("endpoints.provides[0]", PluginManifest.Route.class, "/definitions/endpoint"),
        new Section("capabilities", PluginManifest.CapabilitySection.class, "/properties/capabilities"),
        new Section("capabilities.required[0]", PluginManifest.CapabilityRef.class, "/definitions/capabilityRef"),
        new Section("queries", PluginManifest.ContractSection.class, "/properties/queries"),
        new Section("queries.provides[0]", PluginManifest.ContractRef.class, "/definitions/queryProvider"),
        new Section("queries.consumes[0]", PluginManifest.ContractRef.class, "/definitions/queryConsumer"),
        new Section("commands", PluginManifest.ContractSection.class, "/properties/commands"),
        new Section("commands.provides[0]", PluginManifest.ContractRef.class, "/definitions/commandProvider"),
        new Section("commands.consumes[0]", PluginManifest.ContractRef.class, "/definitions/commandConsumer"),
        new Section("events", PluginManifest.EventSection.class, "/properties/events"),
        new Section("events.publishes[0]", PluginManifest.EventPublish.class, "/definitions/eventPublish"),
        new Section("events.subscribes[0]", PluginManifest.EventSubscribe.class, "/definitions/eventSubscribe"),
        new Section("tasks", PluginManifest.TaskSection.class, "/properties/tasks"),
        new Section("tasks.provides[0]", PluginManifest.Task.class, "/definitions/task"),
        new Section("internalContracts", PluginManifest.InternalContractSection.class, "/properties/internalContracts"),
        new Section("internalContracts.provides[0]", PluginManifest.ProvidedInternalContract.class,
            "/definitions/providedInternalContract"),
        new Section("externalServices[0]", PluginManifest.ExternalService.class, "/definitions/externalService"),
        new Section("data", PluginManifest.DataSection.class, "/definitions/dataSection"),
        new Section("data.custodialWrites[0]", PluginManifest.CustodialWrite.class, "/definitions/custodialWrite"),
        new Section("permissions[0]", PluginManifest.Permission.class, "/definitions/permission"),
        new Section("permissions[0].grants[0]", PluginManifest.Grant.class, "/definitions/permissionGrant"),
        new Section("config[0]", PluginManifest.ConfigEntry.class, "/definitions/configEntry"),
        new Section("ui", PluginManifest.UiSection.class, "/definitions/uiSection"),
        new Section("ui.web", PluginManifest.UiPlatform.class, "/definitions/uiPlatform"));

    /** The version ranges of {@link #BASE}. */
    private static final List<String> RANGES = List.of("runtime.supportedRange", "capabilities.required[0].version",
        "queries.consumes[0].versionRange", "commands.consumes[0].versionRange", "events.subscribes[0].schemaRange",
        "ui.web.runtimeRange");

    /** The exact versions of {@link #BASE}. */
    private static final List<String> VERSIONS = List.of("metadata.version", "runtime.compiledAgainst",
        "modules[0].version", "events.publishes[0].version", "internalContracts.provides[0].contractVersion");

    private final PluginManifestLoader loader = new PluginManifestLoader();

    @Test
    void theBaseLoads() {
        assertThatCode(() -> loader.loadFromString(BASE)).doesNotThrowAnyException();
    }

    /** The examples in queue item 17's row: before D152 each loaded and took no effect. */
    @ParameterizedTest(name = "{0}[0].{1}")
    @CsvSource({
        "commands.consumes, scopePolicyRef, platform",
        "commands.consumes, handlerId, sample-plugin.ship-order.v1",
        "commands.provides, versionRange, '>=1.0.0 <2.0.0'",
        "queries.provides, retryPolicyRef, query-no-retry",
        "queries.provides, idempotencyPolicyRef, command-key"})
    void aFieldOfAnotherEntryDoesNotLoad(String entry, String field, String value) {
        assertRefused(with(entry + "[0]", field, JsonNodeFactory.instance.stringNode(value)), entry + "[0]." + field);
    }

    /**
     * The model has a field for what the schema takes and for nothing else, so that no code can read a name no manifest
     * may have (convergence list 45x-5). Earlier names had stayed: {@code routes}, an event's {@code schema}.
     */
    @Test
    void theModelHasTheFieldsTheSchemaTakes() {
        JsonNode schema = schema();
        Map<Class<?>, Set<String>> taken = new LinkedHashMap<>();
        for (Section section : SECTIONS) {
            Set<String> names = taken.computeIfAbsent(section.model(), model -> new TreeSet<>());
            schema.at(section.schemaPointer() + "/properties").propertyNames().forEach(names::add);
        }
        Map<Class<?>, Set<String>> held = new LinkedHashMap<>();
        Stream.concat(Stream.of(PluginManifest.class), Stream.of(PluginManifest.class.getDeclaredClasses()))
            .forEach(model -> held.put(model, Stream.of(model.getDeclaredFields())
                .filter(field -> !field.isSynthetic() && !Modifier.isStatic(field.getModifiers()))
                .map(PluginManifestVectorsTest::jsonName).collect(Collectors.toCollection(TreeSet::new))));

        assertThat(held).containsExactlyInAnyOrderEntriesOf(taken);
    }

    /** The names a manifest had before the schema are refused like any other the schema does not take. */
    @ParameterizedTest(name = "{0} {1}")
    @CsvSource({
        "'', routes",
        "endpoints.provides[0], id",
        "endpoints.provides[0], handler",
        "endpoints.provides[0], accessPolicy",
        "queries.provides[0], id",
        "queries.provides[0], schema",
        "commands.provides[0], handler",
        "events.publishes[0], id",
        "events.publishes[0], schema"})
    void anEarlierNameDoesNotLoad(String entry, String field) {
        assertRefused(with(entry, field, JsonNodeFactory.instance.stringNode("sample")),
            entry.isEmpty() ? field : entry + "." + field);
    }

    /** A query and a command, provided and consumed, share one class of the model: each takes only its own fields. */
    @TestFactory
    Stream<DynamicTest> noDeclarationTakesAFieldItsSchemaLeavesOut() {
        JsonNode schema = schema();
        List<DynamicTest> tests = new ArrayList<>();
        for (Section section : SECTIONS) {
            Set<String> allowed = new LinkedHashSet<>();
            schema.at(section.schemaPointer() + "/properties").propertyNames().forEach(allowed::add);
            assertThat(allowed).as("the schema describes " + section.path()).isNotEmpty();
            for (Field field : section.model().getDeclaredFields()) {
                String name = jsonName(field);
                if (Modifier.isStatic(field.getModifiers()) || allowed.contains(name)) {
                    continue;
                }
                String path = section.path().isEmpty() ? name : section.path() + "." + name;
                tests.add(DynamicTest.dynamicTest(path, () -> assertRefused(with(section.path(), name, value(field)),
                    path)));
            }
        }
        // The fields queue item 17 found, among them: a run that generates none of them has stopped looking.
        assertThat(tests).extracting(DynamicTest::getDisplayName).contains("commands.consumes[0].handlerId",
            "commands.provides[0].versionRange", "queries.provides[0].idempotencyPolicyRef");
        return tests.stream();
    }

    /**
     * A capability has one id on every host, the full name of its contract's type (root BRX-RS-CAP-005): its simple
     * name, a name of the provider's own or a package does not load.
     */
    @ParameterizedTest
    @ValueSource(strings = {"PersistenceCapability", "persistence", "event-bus", "io.runtime.sdk.capability"})
    void aCapabilityIsNamedByTheFullNameOfItsType(String name) {
        assertRefused(with("capabilities.required[0]", "id", JsonNodeFactory.instance.stringNode(name)),
            "capabilities.required[0].id");
    }

    /**
     * Nothing stands in for a policy that is left out (root BRX-RS-MANIFEST-017, MANIFEST-018): an endpoint says who
     * may call it, on what its permissions are decided, where its tenant comes from and how long it may take; an
     * external service says how its calls are authenticated, and a Data Owner where its tables come from.
     */
    @ParameterizedTest(name = "{0}.{1}")
    @CsvSource({
        "endpoints.provides[0].authentication, mode",
        "endpoints.provides[0].authentication, policyRef",
        "endpoints.provides[0].authorization, resourcePolicyRef",
        "endpoints.provides[0].tenantContext, mode",
        "endpoints.provides[0].timeout, policyRef",
        "endpoints.provides[0].idempotency, mode",
        "externalServices[0], authPolicyRef",
        "data, migrationLocation"})
    void aPolicyThatIsLeftOutIsNotFilledIn(String section, String field) {
        ObjectNode manifest = base();
        ((ObjectNode) at(manifest, section)).remove(field);
        assertRefused(yaml(manifest), section + "." + field);
    }

    /** Permissions come with how they are decided, and a decision with the permissions it is about. */
    @ParameterizedTest
    @ValueSource(strings = {"permissions", "decision"})
    void permissionsAndTheirDecisionAreDeclaredTogether(String leftOut) {
        ObjectNode manifest = base();
        ((ObjectNode) at(manifest, "endpoints.provides[0].authorization")).remove(leftOut);
        assertThatThrownBy(() -> loader.loadFromString(yaml(manifest)))
            .isInstanceOf(ManifestValidationException.class)
            .hasMessageContaining("endpoints.provides[0].authorization")
            .hasMessageContaining("permissions=[decision]");
    }

    /** Blanks name no folder: the migrations would be looked for at the root of the class path. */
    @ParameterizedTest(name = "[{0}]")
    @ValueSource(strings = {"", " ", "db/migration/sample plugin"})
    void theMigrationLocationIsAPathWithoutBlanks(String location) {
        assertRefused(with("data", "migrationLocation", JsonNodeFactory.instance.stringNode(location)),
            "data.migrationLocation");
    }

    /** An empty reference names nothing (root BRX-RS-MANIFEST-018). */
    @ParameterizedTest(name = "{0}.{1}")
    @CsvSource({
        "authentication, policyRef",
        "authorization, resourcePolicyRef",
        "tenantContext, sourcePolicyRef",
        "timeout, policyRef"})
    void anEmptyPolicyReferenceDoesNotLoad(String section, String field) {
        String path = "endpoints.provides[0]." + section;
        assertRefused(with(path, field, JsonNodeFactory.instance.stringNode("")), path + "." + field);
    }

    /**
     * An endpoint's policy sections take their own fields only. The runtime would not act on any other, so it must not
     * look declared: a second name of the resource policy, a tenant source in words, a step-up outside its section
     * (root BRX-RS-SECURITY-015), a limit of the endpoint's own.
     */
    @ParameterizedTest(name = "{0}.{1}")
    @CsvSource({
        "authentication, acr",
        "authentication, max_age",
        "authorization, policyRef",
        "tenantContext, source",
        "timeout, seconds",
        "idempotency, writeContract",
        "idempotency, keySource"})
    void anEndpointsPolicySectionsTakeOnlyTheirOwnFields(String section, String field) {
        String path = "endpoints.provides[0]." + section;
        assertRefused(with(path, field, JsonNodeFactory.instance.stringNode("sample-plugin.thing")),
            path + "." + field);
    }

    /** Root BRX-RS-SECURITY-015: how strongly and how lately the caller has proven who they are, both or neither. */
    @Test
    void anEndpointMayAskForARecentProofInFull() {
        String path = "endpoints.provides[0].authentication";
        ObjectNode asked = JsonNodeFactory.instance.objectNode().put("acr", "brix:aal2")
            .put("maxAgePolicyRef", "staff-step-up");

        PluginManifest manifest = loader.loadFromString(with(path, "stepUp", asked));
        assertThat(manifest.getEndpoints().getProvides().get(0).getAuthentication().get("stepUp"))
            .isEqualTo(Map.of("acr", "brix:aal2", "maxAgePolicyRef", "staff-step-up"));

        for (String field : List.of("acr", "maxAgePolicyRef")) {
            ObjectNode half = asked.deepCopy();
            half.remove(field);
            assertRefused(with(path, "stepUp", half), path + ".stepUp." + field);
            assertRefused(with(path, "stepUp", asked.deepCopy().put(field, "")), path + ".stepUp." + field);
        }
        assertRefused(with(path, "stepUp", asked.deepCopy().put("maxAge", "PT15M")), path + ".stepUp.maxAge");
        assertRefused(with(path, "stepUp", JsonNodeFactory.instance.stringNode("brix:aal2")), path + ".stepUp");
        assertRefused(with(path, "stepUp", JsonNodeFactory.instance.nullNode()), path + ".stepUp");
    }

    /** The runtime verifies whoever calls, or the platform has approved the endpoint for anybody: nothing between. */
    @Test
    void anEndpointHasNoOtherWayToKnowItsCaller() {
        assertRefused(with("endpoints.provides[0].authentication", "mode",
            JsonNodeFactory.instance.stringNode("setup-token")), "endpoints.provides[0].authentication.mode");
    }

    /** Every section the schema requires is there, even when it declares nothing (root BRX-RS-MANIFEST-001). */
    @ParameterizedTest
    @ValueSource(strings = {"apiVersion", "kind", "metadata", "runtime", "modules", "endpoints", "capabilities",
        "queries", "commands", "events", "tasks"})
    void noSectionTheSchemaRequiresIsLeftOut(String section) {
        ObjectNode manifest = base();
        manifest.remove(section);
        assertRefused(yaml(manifest), section);
    }

    /**
     * Every range in a manifest is a Brix Range v1 (root BRX-RS-CAP-007 to CAP-010), judged by the official vectors:
     * the schema refuses a text that is none, and the loader a range whose lower bound is not below its upper bound,
     * which no version fits.
     */
    @TestFactory
    Stream<DynamicTest> everyRangeIsABrixRange() throws IOException {
        JsonNode ranges = vectors().get("ranges");
        List<DynamicTest> tests = new ArrayList<>();
        for (String place : RANGES) {
            for (JsonNode vector : ranges.get("valid")) {
                ObjectNode manifest = base();
                // A plugin supports the runtime it is compiled against.
                set(manifest, "runtime.compiledAgainst", place.equals("runtime.supportedRange")
                    ? vector.get("contains").get(0).stringValue() : "3.2.0");
                tests.add(vectorTest(manifest, place, vector.get("range").stringValue(), text ->
                    assertThatCode(() -> loader.loadFromString(text)).doesNotThrowAnyException()));
            }
            for (JsonNode range : ranges.get("malformed")) {
                tests.add(vectorTest(base(), place, range.stringValue(), text -> assertRefused(text, place)));
            }
            for (JsonNode range : ranges.get("empty")) {
                tests.add(vectorTest(base(), place, range.stringValue(), text ->
                    assertThatThrownBy(() -> loader.loadFromString(text))
                        .isInstanceOf(ManifestValidationException.class)
                        .hasMessageContaining("[" + place + "]")
                        .hasMessageContaining("lower bound")));
            }
        }
        return tests.stream();
    }

    /** Every exact version in a manifest is written as Semantic Versioning 2.0.0 writes it. */
    @TestFactory
    Stream<DynamicTest> everyVersionIsASemanticVersion() throws IOException {
        JsonNode versions = vectors().get("versions");
        List<DynamicTest> tests = new ArrayList<>();
        for (String place : VERSIONS) {
            for (JsonNode version : versions.get("malformed")) {
                tests.add(vectorTest(base(), place, version.stringValue(), text -> assertRefused(text, place)));
            }
        }
        for (JsonNode version : versions.get("valid")) {
            tests.add(vectorTest(base(), "metadata.version", version.stringValue(), text ->
                assertThatCode(() -> loader.loadFromString(text)).doesNotThrowAnyException()));
        }
        return tests.stream();
    }

    private static DynamicTest vectorTest(ObjectNode manifest, String place, String text,
            Consumer<String> expectation) {
        set(manifest, place, text);
        return DynamicTest.dynamicTest(place + " [" + text + "]", () -> expectation.accept(yaml(manifest)));
    }

    /** The version a plugin is compiled against is one it supports (root BRX-RS-CAP-018). */
    @ParameterizedTest(name = "{0} in {1}")
    @CsvSource({
        "3.2.0, '>=3.3.0 <4.0.0'",
        "4.0.0, '>=3.2.0 <4.0.0'",
        "3.3.0-rc.1, '>=3.2.0 <4.0.0'"})
    void aPluginSupportsTheRuntimeItIsCompiledAgainst(String compiledAgainst, String supported) {
        ObjectNode manifest = base();
        set(manifest, "runtime.compiledAgainst", compiledAgainst);
        set(manifest, "runtime.supportedRange", supported);

        assertThatThrownBy(() -> loader.loadFromString(yaml(manifest)))
            .isInstanceOf(ManifestValidationException.class)
            .hasMessageContaining("[runtime.supportedRange]")
            .hasMessageContaining(compiledAgainst);
    }

    /**
     * A reference to a contract's schema is always complete (root BRX-RS-MANIFEST-025): whose contract, which one, and
     * its released version. A query and a command have no other version, and an event's own must be the same.
     */
    @TestFactory
    Stream<DynamicTest> aContractsSchemaReferenceCarriesItsVersion() {
        List<DynamicTest> tests = new ArrayList<>();
        for (String place : List.of("queries.provides[0].request.schemaRef", "queries.provides[0].response.schemaRef",
                "commands.provides[0].request.schemaRef", "events.publishes[0].schemaRef")) {
            for (String reference : List.of("sample-plugin/thing/1.0.0", "brix://schemas/",
                    "brix://schemas/thing/1.0.0", "brix://schemas/sample-plugin/thing",
                    "brix://schemas/sample-plugin/thing/",
                    "brix://schemas/sample-plugin/thing/latest", "brix://schemas/sample-plugin/thing/1.0",
                    "brix://schemas/sample-plugin/thing/01.0.0", "brix://schemas/sample-plugin/thing/1.0.0-rc.1",
                    "brix://schemas/sample-plugin/thing/1.0.0/more")) {
                tests.add(vectorTest(base(), place, reference, text ->
                    assertThatThrownBy(() -> loader.loadFromString(text))
                        .isInstanceOf(ManifestValidationException.class)
                        .hasMessageContaining("[" + place + "]")));
            }
        }
        return tests.stream();
    }

    /** A version of its own would be one no subscriber's range was judged by. */
    @ParameterizedTest
    @ValueSource(strings = {"1.0.1", "1.0.0-rc.1", "1.0.0+build.7"})
    void anEventHasTheVersionOfItsSchema(String version) {
        ObjectNode manifest = base();
        set(manifest, "events.publishes[0].version", version);

        assertThatThrownBy(() -> loader.loadFromString(yaml(manifest)))
            .isInstanceOf(ManifestValidationException.class)
            .hasMessageContaining("[events.publishes[0].version]")
            .hasMessageContaining("brix://schemas/sample-plugin/thing-changed/1.0.0");
    }

    /** A plugin manifest declares no {@code internalContracts.requires} (root BRX-RS-MANIFEST-001). */
    @Test
    void aPluginRequiresNoInternalContract() {
        ArrayNode requires = JsonNodeFactory.instance.arrayNode();
        requires.addObject()
            .put("contractId", "platform-tenant.administration")
            .put("contractType", "io.example.TenantAdministration")
            .put("versionRange", ">=1.0.0 <2.0.0")
            .put("required", true)
            .put("privilegeAllowlistRef", "tenant-administration");
        assertRefused(with("internalContracts", "requires", requires), "internalContracts.requires");
    }

    /** The manifests in this repository are the valid vectors (root BRX-RS-CAP-010). */
    @ParameterizedTest
    @ValueSource(strings = {
        "../../samples/sample-orders-server/src/main/resources/META-INF/brix/plugin-manifest.yaml",
        "../../samples/sample-shipping-server/src/main/resources/META-INF/brix/plugin-manifest.yaml",
        "../../platform-commons/packages/server/platform-identity/src/main/resources/META-INF/brix/plugin-manifest.yaml",
        "../../platform-commons/packages/server/platform-tenant/src/main/resources/META-INF/brix/plugin-manifest.yaml",
        "../../platform-commons/packages/server/platform-auth/src/main/resources/META-INF/brix/plugin-manifest.yaml",
        "../../platform-commons/packages/server/platform-audit/platform-audit-server/src/main/resources/META-INF/brix/"
            + "plugin-manifest.yaml",
        "../../infra-adapters/packages/server/infra-adapter-persistence-jpa/src/test/resources/META-INF/brix/"
            + "plugin-manifest.yaml",
        "../runtime-orchestrator/src/test/resources/META-INF/brix/plugin-manifest.yaml"})
    void theRepositorysManifestsLoad(String file) throws IOException {
        Path path = Path.of(file);
        assumeTrue(Files.exists(path), "the manifests sit next to the runtime SDK in the repository");
        String manifest = Files.readString(path, StandardCharsets.UTF_8);
        assertThat(PluginManifestSchema.check(YAML.readTree(manifest)).getErrors()).isEmpty();
        assertThatCode(() -> loader.loadFromString(manifest)).doesNotThrowAnyException();
    }

    private void assertRefused(String manifest, String field) {
        assertThatThrownBy(() -> loader.loadFromString(manifest))
            .as(field)
            .isInstanceOf(ManifestValidationException.class)
            .hasMessageContaining("[" + field + "]")
            .hasMessageContaining("plugin-manifest.schema.json");
    }

    /** {@link #BASE} with one more field at the given path. */
    private static String with(String path, String field, JsonNode value) {
        ObjectNode manifest = base();
        ((ObjectNode) at(manifest, path)).set(field, value);
        return yaml(manifest);
    }

    /** The official vectors, one file for the schemas, the runtime and the scaffold (root BRX-RS-CAP-010). */
    private static JsonNode vectors() throws IOException {
        return JsonMapper.builder().build().readTree(Files.readString(
            Path.of("../../platform-devtools/schemas/brix-range.v1.vectors.json"), StandardCharsets.UTF_8));
    }

    /** Writes a text at a path that ends in a field, such as {@code events.publishes[0].version}. */
    private static void set(ObjectNode manifest, String path, String value) {
        int dot = path.lastIndexOf('.');
        ((ObjectNode) at(manifest, path.substring(0, dot))).put(path.substring(dot + 1), value);
    }

    private static JsonNode at(ObjectNode manifest, String path) {
        JsonNode node = manifest;
        if (path.isEmpty()) {
            return node;
        }
        for (String step : path.split("\\.")) {
            Matcher matcher = PATH_STEP.matcher(step);
            assertThat(matcher.matches()).as(step).isTrue();
            node = node.get(matcher.group(1));
            if (matcher.group(2) != null) {
                node = node.get(Integer.parseInt(matcher.group(2)));
            }
            assertThat(node).as(path + " in the base manifest").isNotNull();
        }
        return node;
    }

    /** A value of the type the model reads, so that the schema's objection is the only one. */
    private static JsonNode value(Field field) {
        JsonNodeFactory nodes = JsonNodeFactory.instance;
        Class<?> type = field.getType();
        if (type == Boolean.class || type == boolean.class) {
            return nodes.booleanNode(true);
        }
        if (Map.class.isAssignableFrom(type)) {
            return nodes.objectNode().put("schemaRef", "brix://schemas/sample-plugin/thing/1.0.0");
        }
        if (List.class.isAssignableFrom(type)) {
            return nodes.arrayNode();
        }
        return nodes.stringNode("sample-plugin.thing");
    }

    private static String jsonName(Field field) {
        JsonProperty property = field.getAnnotation(JsonProperty.class);
        return property != null && !property.value().isEmpty() ? property.value() : field.getName();
    }

    private static ObjectNode base() {
        return (ObjectNode) YAML.readTree(BASE);
    }

    private static String yaml(JsonNode manifest) {
        return YAML.writeValueAsString(manifest);
    }

    private static JsonNode schema() {
        try (InputStream in = PluginManifestVectorsTest.class.getClassLoader()
                .getResourceAsStream(PluginManifestSchema.RESOURCE)) {
            assertThat(in).as(PluginManifestSchema.RESOURCE).isNotNull();
            return JsonMapper.builder().build().readTree(in);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private record Section(String path, Class<?> model, String schemaPointer) {
    }
}
