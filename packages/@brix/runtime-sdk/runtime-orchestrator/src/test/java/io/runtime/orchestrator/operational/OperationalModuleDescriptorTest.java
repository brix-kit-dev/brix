/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.operational;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import io.runtime.orchestrator.endpoint.EndpointAccessPolicy;
import io.runtime.orchestrator.endpoint.EndpointContract;
import io.runtime.orchestrator.endpoint.TestEndpointAccessPolicies;
import io.runtime.orchestrator.endpoint.TestEndpointContracts;
import io.runtime.orchestrator.plugin.TestRanges;

class OperationalModuleDescriptorTest {

    @Test
    void bundledSchemaMatchesDevtoolsAuthoringSchema() throws Exception {
        assertArrayEquals(
            Files.readAllBytes(Path.of("../../platform-devtools/schemas/platform-operational.schema.json")),
            Files.readAllBytes(Path.of(
                "src/main/resources/META-INF/schemas/platform-operational.schema.json")));
    }

    /** Every manifest writes its versions and ranges in one syntax (root BRX-RS-CAP-007, CAP-010). */
    @Test
    void versionsAndRangesAreWrittenAsInAPluginManifest() throws Exception {
        JsonNode operational = JsonMapper.builder().build().readTree(Files.readAllBytes(Path.of(
            "src/main/resources/META-INF/schemas/platform-operational.schema.json")));
        JsonNode plugin = JsonMapper.builder().build().readTree(Files.readAllBytes(Path.of(
            "../runtime-manifest/src/main/resources/META-INF/schemas/plugin-manifest.schema.json")));

        assertEquals(plugin.at("/definitions/semver/pattern").stringValue(),
            operational.at("/$defs/semver/pattern").stringValue());
        assertEquals(plugin.at("/definitions/range/pattern").stringValue(),
            operational.at("/$defs/brixRange/pattern").stringValue());
    }

    /** No version fits a range whose lower bound is not below its upper bound (root BRX-RS-CAP-009). */
    @Test
    void anEmptyRuntimeRangeIsRefused(@TempDir Path directory) {
        OperationalRuntimeException refused = assertThrows(OperationalRuntimeException.class, () -> loadWith(directory,
            PLATFORM_ACCESS, "\">=3.2.0 <4.0.0\"", "\">=4.0.0 <3.2.0\""));

        assertEquals("operational.descriptor.invalid", refused.diagnosticCode());
        assertTrue(refused.getMessage().contains(">=4.0.0 <3.2.0"), refused.getMessage());
    }

    @Test
    void strictLoaderAcceptsTheServiceLoaderFixture() {
        OperationalModuleDescriptor descriptor = new OperationalModuleDescriptorLoader().load(
            getClass().getClassLoader().getResource(
                OperationalModuleDescriptorLoader.DESCRIPTOR_RESOURCE));

        assertEquals("runtime-test-operational", descriptor.identity().moduleId());
        assertEquals(1, descriptor.endpoints().size());
        EndpointAccessPolicy policy = descriptor.endpoints().get("runtime.status.v1").accessPolicy();
        assertEquals(EndpointAccessPolicy.TokenPolicy.PLATFORM_TOKEN, policy.tokenPolicy());
        assertEquals(java.util.Set.of("platform:runtime:read"), policy.permissions());
        assertEquals(EndpointAccessPolicy.TenantContextMode.FORBIDDEN, policy.tenantContext());
    }

    /** Root BRX-RS-SECURITY-015; super-admin BRX-SA-AUTH-007. */
    @Test
    void anEndpointMayAskItsCallerToHaveConfirmedLatelyWhoTheyAre(@TempDir Path directory) throws Exception {
        String asking = PLATFORM_ACCESS.replace("    policyRef: platform-token\n", """
                policyRef: platform-token
                stepUp:
                  acr: brix:aal2-phr
                  maxAgePolicyRef: platform-step-up
            """);

        assertEquals(Optional.of(new EndpointAccessPolicy.StepUp("brix:aal2-phr", "platform-step-up")),
            accessPolicy(load(directory, asking)).stepUp());
        assertEquals(Optional.empty(), accessPolicy(load(directory, PLATFORM_ACCESS)).stepUp());
        for (String broken : List.of(
                asking.replace("      acr: brix:aal2-phr\n", ""),
                asking.replace("      maxAgePolicyRef: platform-step-up\n", ""),
                asking.replace("platform-step-up", "whenever"),
                asking.replace("brix:aal2-phr", "brix:aal1"),
                asking.replace("maxAgePolicyRef: platform-step-up", "maxAge: PT5M"))) {
            OperationalRuntimeException refused =
                assertThrows(OperationalRuntimeException.class, () -> load(directory, broken), broken);
            assertEquals("operational.descriptor.invalid", refused.diagnosticCode(), broken);
            assertTrue(refused.getMessage().contains("step"), refused.getMessage());
        }
    }

    private static EndpointAccessPolicy accessPolicy(OperationalModuleDescriptor descriptor) {
        return descriptor.endpoints().values().iterator().next().accessPolicy();
    }

    @Test
    void anAuthenticatedOperationalEndpointTakesThePlatformTokenOnly(@TempDir Path directory) {
        OperationalRuntimeException failure = assertThrows(
            OperationalRuntimeException.class,
            () -> load(directory, """
                  authentication:
                    mode: required
                    policyRef: identity-token
                  authorization:
                    resourcePolicyRef: request-credential
                """));

        assertEquals("operational.descriptor.invalid", failure.diagnosticCode());
        assertTrue(failure.getMessage().contains("authentication.policyRef=platform-token"), failure.getMessage());
    }

    static Stream<Arguments> accessSectionsOfAnotherShape() {
        return Stream.of(
            Arguments.of("authentication/policyRef", "a token policy is named", PLATFORM_ACCESS.replace(
                "    policyRef: platform-token\n", "")),
            Arguments.of("authentication/mode", "so is a mode", PLATFORM_ACCESS.replace("    mode: required\n", "")),
            Arguments.of("authentication/acr", "a field the runtime does not enforce", PLATFORM_ACCESS.replace(
                "    mode: required\n", "    mode: required\n    acr: brix:aal2-phr\n")),
            Arguments.of("authentication/mode", "the retired mode", PLATFORM_ACCESS.replace(
                "mode: required", "mode: bootstrap-setup")),
            Arguments.of("authorization/policyRef", "a permission hidden in a field of its own",
                PLATFORM_ACCESS.replace(
                    "    decision: all\n", "    decision: all\n    policyRef: platform:runtime:write\n")),
            Arguments.of("authorization/decision", "permissions without their decision", PLATFORM_ACCESS.replace(
                "    decision: all\n", "")),
            Arguments.of("authorization/resourcePolicyRef", "a resource policy is named", PLATFORM_ACCESS.replace(
                "    resourcePolicyRef: granted-scope\n", "")));
    }

    /** Root BRX-RS-MANIFEST-017, MANIFEST-018; standard-link plan D300: the schema names the fields of each section. */
    @ParameterizedTest(name = "{0}: {1}")
    @MethodSource("accessSectionsOfAnotherShape")
    void anAccessSectionHasItsOwnFieldsAndNoOther(String field, String why, String access, @TempDir Path directory) {
        OperationalRuntimeException failure =
            assertThrows(OperationalRuntimeException.class, () -> load(directory, access));

        assertEquals("operational.descriptor.invalid", failure.diagnosticCode());
        for (String name : field.split("/")) {
            assertTrue(failure.getMessage().contains(name), failure.getMessage());
        }
    }

    /** The other three sections of an endpoint, too: a tenant source in words, a limit of its own, a key's name. */
    @ParameterizedTest(name = "{0}.{1}")
    @CsvSource({"tenantContext, source", "timeout, seconds", "idempotency, keyHeader"})
    void theOtherSectionsHaveTheirOwnFieldsAndNoOtherEither(String section, String field, @TempDir Path directory) {
        OperationalRuntimeException failure = assertThrows(OperationalRuntimeException.class,
            () -> loadWith(directory, PLATFORM_ACCESS, section + ":\n",
                section + ":\n        " + field + ": anything\n"));

        assertEquals("operational.descriptor.invalid", failure.diagnosticCode());
        assertTrue(failure.getMessage().contains(section), failure.getMessage());
        assertTrue(failure.getMessage().contains(field), failure.getMessage());
    }

    @Test
    void aRegisteredCrossTenantAccessIsNoOperationalModules(@TempDir Path directory) {
        // Multi-tenant §6.4; standard-link plan D300: every registered one belongs to a plugin, platform-tenant.
        OperationalRuntimeException failure = assertThrows(OperationalRuntimeException.class,
            () -> loadWith(directory, PLATFORM_ACCESS, "mode: forbidden\n",
                "mode: forbidden\n        sourcePolicyRef: first-owner-invitation-resolution\n"));

        assertEquals("operational.descriptor.invalid", failure.diagnosticCode());
        assertTrue(failure.getMessage().contains("which only platform-tenant may declare"), failure.getMessage());
    }

    @Test
    void anOperationalEndpointDoesNotChangePublicDataWithoutAPermission(@TempDir Path directory) {
        // Multi-tenant BRX-TENANT-AUTHZ-011; standard-link plan D300.
        OperationalRuntimeException failure = assertThrows(OperationalRuntimeException.class,
            () -> loadWith(directory, ANONYMOUS_STATUS, "method: GET\n", "method: POST\n"));

        assertEquals("operational.descriptor.invalid", failure.diagnosticCode());
        assertTrue(failure.getMessage().contains("'public-data' is for a GET"), failure.getMessage());

        // Whoever builds the declaration, not only the loader.
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
            () -> new OperationalModuleDescriptor.EndpointDeclaration("runtime.status.v1", "post",
                "/api/platform/runtime/status", "runtime.status", TestEndpointAccessPolicies.anonymous(),
                TestEndpointContracts.any()));
        assertTrue(refused.getMessage().contains("'public-data' is for a GET, not for a POST"), refused.getMessage());
    }

    @Test
    void theBootstrapSessionIsAcceptedByTheBootstrapEntriesOnly(@TempDir Path directory) throws Exception {
        // super-admin 4.0.1 BRX-SA-BOOT-004; standard-link plan point 10b-7a (D97).
        EndpointAccessPolicy bootstrap = EndpointAccessPolicy.fromDeclaration(
            java.util.Map.of("mode", "required", "policyRef", "bootstrap-setup"),
            java.util.Map.of("permissions", java.util.List.of("bootstrap:create-first-admin"), "decision", "all",
                "resourcePolicyRef", "granted-scope"),
            java.util.Map.of("mode", "forbidden"));
        OperationalModuleDescriptor.EndpointDeclaration entry = new OperationalModuleDescriptor.EndpointDeclaration(
            "platform.bootstrap.create.v1", "POST", "/api/platform/bootstrap/create", "platform.bootstrap.create",
            bootstrap, TestEndpointContracts.any());
        assertEquals(EndpointAccessPolicy.TokenPolicy.BOOTSTRAP_SETUP, entry.accessPolicy().tokenPolicy());

        IllegalArgumentException elsewhere = assertThrows(IllegalArgumentException.class,
            () -> new OperationalModuleDescriptor.EndpointDeclaration(
                "platform.tenants.create.v1", "POST", "/api/platform/tenants", "platform.tenants.create", bootstrap,
                TestEndpointContracts.any()));
        assertTrue(elsewhere.getMessage().contains("/api/platform/bootstrap/"), elsewhere.getMessage());
        OperationalRuntimeException loaded = assertThrows(OperationalRuntimeException.class,
            () -> load(directory, """
                  authentication:
                    mode: required
                    policyRef: bootstrap-setup
                  authorization:
                    permissions:
                      - bootstrap:create-first-admin
                    decision: all
                    resourcePolicyRef: granted-scope
                """));
        assertTrue(loaded.getMessage().contains("/api/platform/bootstrap/"), loaded.getMessage());
    }

    @Test
    void anAnonymousEndpointHasNoPermissions(@TempDir Path directory) throws Exception {
        // Whether the host serves it is another question: ApprovedOpenEndpoints must list it.
        EndpointAccessPolicy policy =
            load(directory, ANONYMOUS_STATUS).endpoints().get("runtime.status.v1").accessPolicy();

        assertEquals(EndpointAccessPolicy.TokenPolicy.APPROVED_ANONYMOUS, policy.tokenPolicy());
        assertEquals(EndpointAccessPolicy.ResourcePolicy.PUBLIC_DATA, policy.resourcePolicy());
        assertTrue(policy.permissions().isEmpty());
    }

    private static OperationalModuleDescriptor load(Path directory, String accessSections) throws Exception {
        return load(directory, accessSections, "not-applicable");
    }

    private static OperationalModuleDescriptor load(Path directory, String accessSections, String idempotency)
            throws Exception {
        return load(directory, accessSections, idempotency, "interactive-read");
    }

    private static OperationalModuleDescriptor load(Path directory, String accessSections, String idempotency,
            String timeout) throws Exception {
        return load(directory, accessSections, idempotency, timeout, "");
    }

    private static OperationalModuleDescriptor load(Path directory, String accessSections, String idempotency,
            String timeout, String responseStatus) throws Exception {
        Path descriptor = directory.resolve("platform-operational.yaml");
        Files.writeString(descriptor, """
            apiVersion: brix.io/platform-operational/v1
            kind: PlatformOperationalModule
            moduleKind: platform-operational
            metadata:
              id: runtime-test-operational
              version: 3.2.0
              owner: runtime-tests
            runtime:
              supportedRange: ">=3.2.0 <4.0.0"
            internalContracts:
              provides: []
              requires: []
            privileges:
              allowlist: []
            endpoints:
              provides:
                - endpointId: runtime.status.v1
                  transport: http
                  method: GET
                  path: /api/platform/runtime/status
                  request:
                    schemaRef: brix://schemas/empty/1.0.0
                  response:
                    schemaRef: brix://schemas/runtime/status/1.0.0
            """ + responseStatus + """
                  handlerId: runtime.status
            """ + accessSections.stripTrailing().indent(4) + """
                  tenantContext:
                    mode: forbidden
                  timeout:
                    policyRef: TIMEOUT
                  idempotency:
                    mode: IDEMPOTENCY
            tasks:
              provides: []
            """.replace("IDEMPOTENCY", idempotency).replace("TIMEOUT", timeout));
        return new OperationalModuleDescriptorLoader().load(descriptor.toUri().toURL());
    }

    /** The same module, which loads, with one text of its descriptor changed. */
    private static OperationalModuleDescriptor loadWith(Path directory, String accessSections, String text,
            String other) throws Exception {
        load(directory, accessSections);
        Path descriptor = directory.resolve("platform-operational.yaml");
        String written = Files.readString(descriptor);
        assertTrue(written.contains(text), written);
        Files.writeString(descriptor, written.replace(text, other));
        return new OperationalModuleDescriptorLoader().load(descriptor.toUri().toURL());
    }

    @Test
    void loaderRejectsOptionalIdempotency(@TempDir Path directory) throws Exception {
        // Root BRX-RS-MANIFEST-018; idempotency design D72.
        OperationalRuntimeException failure = assertThrows(OperationalRuntimeException.class,
            () -> load(directory, ANONYMOUS_STATUS, "optional"));

        assertEquals("operational.descriptor.invalid", failure.diagnosticCode());
        assertTrue(failure.getMessage().contains("optional is not provided"), failure.getMessage());
    }

    @Test
    void requiredIdempotencyNamesTheWriteContract(@TempDir Path directory) throws Exception {
        // Idempotency design D79: the record goes with the endpoint's one write.
        OperationalRuntimeException failure = assertThrows(OperationalRuntimeException.class,
            () -> load(directory, PLATFORM_ACCESS, "required"));

        assertEquals("operational.descriptor.invalid", failure.diagnosticCode());
        assertTrue(failure.getMessage().contains("idempotency.writeContract"), failure.getMessage());
    }

    @Test
    void loaderReadsTheWriteContractAndTheRetention(@TempDir Path directory) throws Exception {
        EndpointContract.Replay replay = loadRequired(directory, "POST", PLATFORM_ACCESS, "").endpoints()
            .get("runtime.status.v1").contract().replay();

        assertEquals("runtime.status", replay.handlerId());
        assertEquals("test.write", replay.writeContract());
        assertEquals(Duration.ofHours(24), replay.retention());
        assertTrue(replay.throughContract());
    }

    @ParameterizedTest(name = "[{0}]")
    @ValueSource(strings = {"", "        retentionPolicyRef: idempotency-forever\n"})
    void aRetentionPolicyTheRuntimeDoesNotKnowIsRefusedAndNoneStandsInForOneLeftOut(String retention,
            @TempDir Path directory) {
        OperationalRuntimeException failure = assertThrows(OperationalRuntimeException.class,
            () -> loadRequired(directory, "POST", PLATFORM_ACCESS, retention, "", "test.write"));

        assertEquals("operational.descriptor.invalid", failure.diagnosticCode());
        assertTrue(failure.getMessage().contains("unknown endpoint retention policy"), failure.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"retentionPolicyRef: idempotency-24h", "writeContract: test.write"})
    void anEndpointWithoutResultsToReplayDoesNotSayHowTheyAreKept(String field, @TempDir Path directory) {
        OperationalRuntimeException failure = assertThrows(OperationalRuntimeException.class,
            () -> load(directory, PLATFORM_ACCESS, "not-applicable\n        " + field));

        assertEquals("operational.descriptor.invalid", failure.diagnosticCode());
        assertTrue(failure.getMessage().contains("idempotency." + field.substring(0, field.indexOf(':'))),
            failure.getMessage());
    }

    @Test
    void onlyAWriteMethodHasResultsToReplay(@TempDir Path directory) throws Exception {
        OperationalRuntimeException failure = assertThrows(OperationalRuntimeException.class,
            () -> loadRequired(directory, "GET", PLATFORM_ACCESS, ""));

        assertTrue(failure.getMessage().contains("results to replay"), failure.getMessage());
    }

    @Test
    void anAnonymousEndpointHasNoCallerForItsKeys(@TempDir Path directory) throws Exception {
        OperationalRuntimeException failure = assertThrows(OperationalRuntimeException.class,
            () -> loadRequired(directory, "POST", ANONYMOUS_STATUS.replace("public-data", "request-credential"), ""));

        assertTrue(failure.getMessage().contains("authentication.mode required"), failure.getMessage());
    }

    @Test
    void theWriteContractIsOneTheModuleRequires(@TempDir Path directory) throws Exception {
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
            () -> loadRequired(directory, "POST", PLATFORM_ACCESS, KEPT_A_DAY, "", "other.contract"));

        assertTrue(failure.getMessage().contains("not an internal contract the module requires"), failure.getMessage());
    }

    @Test
    void anOperationalDescriptorThatDeclaresQueriesDoesNotLoad(@TempDir Path directory) throws Exception {
        // Root BRX-RS-HOST-014, HOST-024; RFC-011 §3 (multi-tenant T-3's gate): an operational module reads data only
        // through the internal contracts it requires, so its descriptor declares no queries. The same descriptor loads
        // without the block.
        assertEquals("runtime-test-operational",
            loadRequired(directory, "POST", PLATFORM_ACCESS, "").identity().moduleId());

        // The extra text goes at column 0, so the block is a top-level member of the descriptor.
        OperationalRuntimeException failure = assertThrows(OperationalRuntimeException.class,
            () -> loadRequired(directory, "POST", PLATFORM_ACCESS, """
                queries:
                  consumes:
                    - queryType: tenant.usage
                      versionRange: ">=1.0.0 <2.0.0"
                      required: true
                """));

        assertEquals("operational.descriptor.invalid", failure.diagnosticCode());
        assertTrue(failure.getMessage().contains("queries"), failure.getMessage());
    }

    private static final String PLATFORM_ACCESS = """
          authentication:
            mode: required
            policyRef: platform-token
          authorization:
            permissions:
              - platform:runtime:read
            decision: all
            resourcePolicyRef: granted-scope
        """;

    private static final String KEPT_A_DAY = "        retentionPolicyRef: idempotency-24h\n";

    private static OperationalModuleDescriptor loadRequired(Path directory, String method, String access, String extra)
            throws Exception {
        return loadRequired(directory, method, access, KEPT_A_DAY, extra, "test.write");
    }

    /** A module that requires {@code test.write}, with one endpoint that replays its results. */
    private static OperationalModuleDescriptor loadRequired(Path directory, String method, String access,
            String retention, String extra, String writeContract) throws Exception {
        Path descriptor = directory.resolve("platform-operational.yaml");
        Files.writeString(descriptor, """
            apiVersion: brix.io/platform-operational/v1
            kind: PlatformOperationalModule
            moduleKind: platform-operational
            metadata:
              id: runtime-test-operational
              version: 3.2.0
              owner: runtime-tests
            runtime:
              supportedRange: ">=3.2.0 <4.0.0"
            internalContracts:
              provides: []
              requires:
                - contractId: test.write
                  contractType: java.lang.Runnable
                  versionRange: ">=1.0.0 <2.0.0"
                  required: true
                  privilegeAllowlistRef: test.write
            privileges:
              allowlist:
                - test.write
            endpoints:
              provides:
                - endpointId: runtime.status.v1
                  transport: http
                  method: METHOD
                  path: /api/platform/runtime/status
                  request:
                    schemaRef: brix://schemas/empty/1.0.0
                  response:
                    schemaRef: brix://schemas/runtime/status/1.0.0
                  handlerId: runtime.status
            """.replace("METHOD", method) + access.stripTrailing().indent(4) + """
                  tenantContext:
                    mode: forbidden
                  timeout:
                    policyRef: interactive-write
                  idempotency:
                    mode: required
                    writeContract: WRITE_CONTRACT
            """.replace("WRITE_CONTRACT", writeContract) + retention + extra + """
            tasks:
              provides: []
            """);
        return new OperationalModuleDescriptorLoader().load(descriptor.toUri().toURL());
    }

    @Test
    void loaderReadsTheEndpointsTimeoutPolicy(@TempDir Path directory) throws Exception {
        // Standard-link plan L7.5: the endpoint's deadline comes from its declared policy.
        OperationalModuleDescriptor descriptor = load(directory, ANONYMOUS_STATUS, "not-applicable", "interactive-read");

        assertEquals("interactive-read", descriptor.endpoints().get("runtime.status.v1").timeoutPolicyRef());
    }

    @Test
    void loaderReadsTheEndpointsSchemasAndStatus(@TempDir Path directory) throws Exception {
        // Idempotency design D78: the schemas and the status count as a plugin's do.
        OperationalModuleDescriptor descriptor = load(directory, ANONYMOUS_STATUS, "not-applicable", "interactive-read",
            "        status: 201\n");

        EndpointContract contract = descriptor.endpoints().get("runtime.status.v1").contract();
        assertEquals("brix://schemas/empty/1.0.0", contract.requestSchemaRef());
        assertEquals("brix://schemas/runtime/status/1.0.0", contract.responseSchemaRef());
        assertEquals(201, contract.status());
        assertEquals("interactive-read", contract.timeoutPolicyRef());
    }

    @Test
    void anEndpointThatNamesNoStatusAnswers200(@TempDir Path directory) throws Exception {
        OperationalModuleDescriptor descriptor = load(directory, ANONYMOUS_STATUS, "not-applicable", "interactive-read");

        assertEquals(200, descriptor.endpoints().get("runtime.status.v1").contract().status());
    }

    @Test
    void loaderRejectsAStatusThatIsNotASuccess(@TempDir Path directory) throws Exception {
        OperationalRuntimeException failure = assertThrows(OperationalRuntimeException.class, () -> load(directory,
            ANONYMOUS_STATUS, "not-applicable", "interactive-read", "        status: 500\n"));

        assertEquals("operational.descriptor.invalid", failure.diagnosticCode());
        assertTrue(failure.getMessage().contains("status"), failure.getMessage());
    }

    @Test
    void loaderRejectsATimeoutPolicyTheRuntimeDoesNotKnow(@TempDir Path directory) throws Exception {
        OperationalRuntimeException failure = assertThrows(OperationalRuntimeException.class,
            () -> load(directory, ANONYMOUS_STATUS, "not-applicable", "interactive-forever"));

        assertEquals("operational.descriptor.invalid", failure.diagnosticCode());
        assertTrue(failure.getMessage().contains("unknown endpoint timeout policy"), failure.getMessage());
    }

    private static final String ANONYMOUS_STATUS = """
          authentication:
            mode: anonymous
            policyRef: approved-anonymous
          authorization:
            resourcePolicyRef: public-data
        """;

    @Test
    void descriptorRejectsUnapprovedInternalContractPrivilege() {
        assertThrows(
            IllegalArgumentException.class,
            () -> new OperationalModuleDescriptor(
                new OperationalModuleIdentity("runtime-test", "3.2.0", "runtime"),
                TestRanges.RUNTIME,
                java.util.List.of(),
                java.util.List.of(new OperationalModuleDescriptor.RequiredInternalContract(
                    "test.contract",
                    Runnable.class.getName(),
                    TestRanges.V1,
                    true,
                    "contract.test")),
                java.util.Set.of(),
                java.util.Map.of(),
                java.util.Map.of()));
    }
}
