/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.operational;

import static io.brix.platform.admin.TestEndpointCalls.NO_TRACE;
import static io.brix.platform.admin.TestEndpointCalls.bodyOf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import io.brix.platform.audit.internal.PlatformAuditAdministration;
import io.brix.platform.audit.internal.PlatformAuditEntryView;
import io.brix.platform.audit.internal.PlatformAuditPage;
import io.brix.platform.audit.internal.PlatformAuditQuery;
import io.brix.platform.auth.api.PermissionCode;
import io.brix.platform.identity.internal.BootstrapSessionCommand;
import io.brix.platform.identity.internal.BootstrapSessionView;
import io.brix.platform.identity.internal.BootstrapStatusView;
import io.brix.platform.identity.internal.CompletePlatformSetupCommand;
import io.brix.platform.identity.internal.PlatformBootstrapAdministration;
import io.brix.platform.identity.internal.PlatformIdentityAdministration;
import io.brix.platform.identity.internal.PlatformSetupCompletionView;
import io.brix.platform.identity.internal.SetupLinkRefusedException;
import io.brix.platform.identity.internal.SetupTokenView;
import io.brix.platform.identity.internal.SetupTotpChallengeView;
import io.brix.platform.tenant.internal.InstallationQuotaView;
import io.brix.platform.tenant.internal.TenantAdministration;
import io.runtime.orchestrator.endpoint.DefaultPluginEndpointDispatcher;
import io.runtime.orchestrator.endpoint.EndpointContract;
import io.runtime.orchestrator.endpoint.EndpointRequestInvalidException;
import io.runtime.orchestrator.endpoint.EndpointRoute;
import io.runtime.orchestrator.endpoint.TypedEndpointRules;
import io.runtime.orchestrator.operational.OperationalBootstrapContext;
import io.runtime.orchestrator.operational.OperationalContext;
import io.runtime.orchestrator.operational.OperationalHandlerFactory;
import io.runtime.orchestrator.operational.OperationalModuleDescriptor;
import io.runtime.orchestrator.operational.OperationalModuleDescriptorLoader;
import io.runtime.orchestrator.operational.OperationalModuleIdentity;
import io.runtime.orchestrator.operational.RuntimeOperationalView;
import io.runtime.sdk.capability.AuthFlowCapability;
import io.runtime.sdk.capability.AuthFlowCapability.LoginResult;
import io.runtime.sdk.capability.AuthFlowCapability.LoginStatus;
import io.runtime.sdk.error.BrixException;
import io.runtime.sdk.error.ErrorCategory;
import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.EndpointResponse;
import io.runtime.sdk.plugin.ManagedTask;

/**
 * Every endpoint of platform-admin meets the runtime's rules for a start: its handler names its request type, and the
 * request and response schemas its descriptor names are on the module's class path. The nine entries that used to read
 * their requests themselves are held to their schemas through the dispatcher: a request the schema refuses never
 * reaches the owner, and the answers are the ones the schemas describe (convergence list point 45k-1; root
 * BRX-RS-MANIFEST-017, MANIFEST-018, MANIFEST-022).
 */
class PlatformAdminTypedEntriesTest {

    private static final String STATUS = "platform.bootstrap.status.v1";
    private static final String SESSION = "platform.bootstrap.session.v1";
    private static final String VALIDATE = "platform.auth.setup.validate.v1";
    private static final String INIT = "platform.auth.setup.totp.init.v1";
    private static final String COMPLETE = "platform.auth.setup.complete.v1";
    private static final String LOGIN = "platform.auth.login.v1";
    private static final String LOGIN_TOTP = "platform.auth.login.totp.v1";
    private static final String QUOTA = "platform.license.quota.v1";
    private static final String AUDIT = "platform.audit-logs.list.v1";
    private static final Set<String> NINE = Set.of(STATUS, SESSION, VALIDATE, INIT, COMPLETE, LOGIN, LOGIN_TOTP, QUOTA,
        AUDIT);

    private static final ObjectMapper JSON = JsonMapper.builder().build();

    private final PlatformBootstrapAdministration bootstrap = mock(PlatformBootstrapAdministration.class);
    private final PlatformIdentityAdministration identity = mock(PlatformIdentityAdministration.class);
    private final AuthFlowCapability authFlow = mock(AuthFlowCapability.class);
    private final TenantAdministration tenants = mock(TenantAdministration.class);
    private final PlatformAuditAdministration audit = mock(PlatformAuditAdministration.class);
    private final Map<Class<?>, Object> owners = Map.of(
        PlatformBootstrapAdministration.class, bootstrap,
        PlatformIdentityAdministration.class, identity,
        AuthFlowCapability.class, authFlow,
        TenantAdministration.class, tenants,
        PlatformAuditAdministration.class, audit);

    private final OperationalModuleDescriptor descriptor = new OperationalModuleDescriptorLoader().load(
        getClass().getClassLoader().getResource(OperationalModuleDescriptorLoader.DESCRIPTOR_RESOURCE));
    private final Map<String, OperationalHandlerFactory<? extends EndpointHandler<?, ?>>> factories =
        factories();
    private final DefaultPluginEndpointDispatcher dispatcher = dispatcher();

    @Test
    void everyEndpointMayStart() {
        List<String> problems = new ArrayList<>();
        for (OperationalModuleDescriptor.EndpointDeclaration endpoint : descriptor.endpoints().values()) {
            EndpointContract contract = endpoint.contract();
            TypedEndpointRules.problem(handler(endpoint), contract, getClass().getClassLoader())
                .ifPresent(problem -> problems.add(endpoint.endpointId() + " " + problem));
            for (String schemaRef : List.of(contract.requestSchemaRef(), contract.responseSchemaRef())) {
                String id = schemaId(schemaRef);
                if (!schemaRef.equals(id)) {
                    problems.add(endpoint.endpointId() + ": " + schemaRef
                        + (id == null ? " is not on the class path" : " is a file whose $id is " + id));
                }
            }
        }

        assertEquals(List.of(), problems);
        assertEquals(17, descriptor.endpoints().size(), "the endpoints this test was written for");
    }

    @Test
    void theBootstrapStatusTakesNoParameterAndIsAnsweredAsItsSchemaSays() {
        when(bootstrap.status()).thenReturn(
            new BootstrapStatusView(true, OffsetDateTime.parse("2026-12-21T06:00:30Z"), null));

        refused(STATUS, null, Map.of("open", List.of("false")), Map.of());
        JsonNode answer = answer(call(STATUS, null, Map.of(), Map.of()));

        assertTrue(answer.get("open").asBoolean());
        assertEquals("2026-12-21T06:00:30Z", answer.get("setupCodeExpiresAt").asString());
        assertTrue(answer.get("completedAt").isNull());
        assertEquals(3, answer.size());
        verify(bootstrap, times(1)).status();
    }

    @Test
    void aBootstrapSessionOpensOnlyForARequestItsSchemaAllows() {
        when(bootstrap.openSession(any()))
            .thenReturn(new BootstrapSessionView("BOOTSTRAP_SETUP", "bootstrap-token", 300));
        Map<String, Object> noCode = new HashMap<>();
        noCode.put("setupCode", null);

        for (Object body : List.of(Map.of(), noCode, Map.of("setupCode", ""), Map.of("setupCode", "   "),
                Map.of("setupCode", 42), Map.of("setupCode", "setup-code", "more", "x"), List.of("setup-code"))) {
            refused(SESSION, body, Map.of(), Map.of());
        }
        verify(bootstrap, never()).openSession(any());

        JsonNode answer = answer(call(SESSION, Map.of("setupCode", "setup-code"), Map.of(), Map.of()));
        assertEquals("BOOTSTRAP_SETUP", answer.get("tokenType").asString());
        assertEquals("bootstrap-token", answer.get("accessToken").asString());
        assertEquals(300, answer.get("expiresIn").asLong());
        assertEquals(3, answer.size());
        verify(bootstrap).openSession(new BootstrapSessionCommand("setup-code"));
    }

    @Test
    void aSetupLinkIsLookedAtOnlyWhenTheQueryNamesOneAndALinkThatDoesNotWorkIsTheCallersMistake() {
        when(identity.validateSetupToken("setup-token")).thenReturn(new SetupTokenView(true, 974180454301175808L,
            "admin@example.invalid", "root-admin", "PLATFORM_ADMIN_SETUP",
            OffsetDateTime.parse("2026-12-22T06:00:30Z")));
        when(identity.validateSetupToken("used-token")).thenThrow(new SetupLinkRefusedException("used up"));

        for (Map<String, List<String>> query : List.of(Map.<String, List<String>>of(), Map.of("token", List.of("")),
                Map.of("token", List.of("   ")), Map.of("token", List.of("setup-token", "setup-token")),
                Map.of("token", List.of("setup-token"), "email", List.of("admin@example.invalid")))) {
            refused(VALIDATE, null, query, Map.of());
        }
        verify(identity, never()).validateSetupToken(any());

        JsonNode answer = answer(call(VALIDATE, null, Map.of("token", List.of("setup-token")), Map.of()));
        assertTrue(answer.get("valid").asBoolean());
        assertEquals("974180454301175808", answer.get("identityId").asString());
        assertEquals("admin@example.invalid", answer.get("email").asString());
        assertEquals("root-admin", answer.get("username").asString());
        assertEquals("PLATFORM_ADMIN_SETUP", answer.get("purpose").asString());
        assertEquals("2026-12-22T06:00:30Z", answer.get("expiresAt").asString());

        // It used to be 500 platform.unknown, with the refusal's stack in the log: now the enrollment's refusal.
        BrixException refusal = assertThrows(BrixException.class,
            () -> call(VALIDATE, null, Map.of("token", List.of("used-token")), Map.of()));
        assertEquals("platform-admin.setup_link_invalid", refusal.errorCode().wireCode());
        assertEquals(ErrorCategory.INVALID, refusal.errorCode().category());
    }

    @Test
    void theEnrollmentStartsOnlyForARequestThatNamesALink() {
        when(identity.initTotp("setup-token")).thenReturn(new SetupTotpChallengeView("challenge-1",
            "otpauth://totp/Brix:root-admin?secret=JBSWY3DPEHPK3PXP&issuer=Brix"));

        for (Object body : List.of(Map.of(), Map.of("token", ""), Map.of("token", "   "),
                Map.of("setupToken", "setup-token"), Map.of("token", "setup-token", "challengeId", "challenge-1"))) {
            refused(INIT, body, Map.of(), Map.of());
        }
        verify(identity, never()).initTotp(any());

        JsonNode answer = answer(call(INIT, Map.of("token", "setup-token"), Map.of(), Map.of()));
        assertEquals("challenge-1", answer.get("challengeId").asString());
        assertTrue(answer.get("otpauthUri").asString().startsWith("otpauth://totp/"));
        assertEquals(2, answer.size());
    }

    @Test
    void theSetupCompletesOnlyForARequestItsSchemaAllows() {
        when(identity.completeSetup(any())).thenReturn(new PlatformSetupCompletionView(true));
        Map<String, Object> request = Map.of("token", "setup-token", "challengeId", "challenge-1",
            "password", "quiet river 4f1c2a", "totpCode", "123456");

        List<Map<String, Object>> bodies = new ArrayList<>();
        for (String field : request.keySet()) {
            bodies.add(with(request, field, null));
            bodies.add(with(request, field, "   "));
        }
        for (Object code : List.of("12345", "1234567", "12345a", "123456\n", " 123456", "１２３４５６", 123456)) {
            bodies.add(with(request, "totpCode", code));
        }
        bodies.add(with(request, "notes", "x"));
        for (Map<String, Object> body : bodies) {
            refused(COMPLETE, body, Map.of(), Map.of());
        }
        verify(identity, never()).completeSetup(any());

        JsonNode answer = answer(call(COMPLETE, request, Map.of(), Map.of()));
        assertTrue(answer.get("activated").asBoolean());
        assertEquals(1, answer.size());
        verify(identity).completeSetup(
            new CompletePlatformSetupCommand("setup-token", "challenge-1", "quiet river 4f1c2a", "123456"));
    }

    @Test
    void aPlatformLoginIsTriedOnlyForARequestItsSchemaAllows() {
        when(authFlow.loginPlatformAdmin(any())).thenReturn(new LoginResult(LoginStatus.MFA_REQUIRED, null, null,
            "challenge-token", 42L, "Platform Admin", "admin@example.invalid", "PLATFORM_SUPER_ADMIN",
            List.of("PLATFORM_SUPER_ADMIN"), List.of("platform:tenant:read"), false, true));
        Map<String, Object> request = Map.of("loginId", "admin@example.invalid", "password", "Password!2026");

        for (Object body : List.of(with(request, "loginId", null), with(request, "password", null),
                with(request, "loginId", " "), with(request, "password", ""), with(request, "password", 42),
                with(request, "tenantId", "910001"), List.of("admin@example.invalid"))) {
            refused(LOGIN, body, Map.of(), Map.of());
        }
        verify(authFlow, never()).loginPlatformAdmin(any());

        JsonNode answer = answer(call(LOGIN, request, Map.of(), Map.of()));
        assertEquals("MFA_REQUIRED", answer.get("status").asString());
        assertEquals("challenge-token", answer.get("mfaChallengeToken").asString());
        assertEquals(0, answer.get("expiresIn").asLong());
        assertEquals("42", answer.get("identityId").asString());
        assertFalse(answer.has("accessToken"), "an answer leaves out what it does not have");
        verify(authFlow).loginPlatformAdmin(any());
    }

    /** Such an answer said how long an identity token lasts that it did not carry (convergence list point 45q-2). */
    @Test
    void whoeverMustChangeThePasswordFirstIsToldSoWithoutAnyToken() {
        when(authFlow.loginPlatformAdmin(any())).thenReturn(new LoginResult(LoginStatus.PASSWORD_MUST_CHANGE, null,
            null, null, 42L, "Platform Admin", "admin@example.invalid", null, List.of(), List.of(), true, false));

        JsonNode answer = answer(call(LOGIN, Map.of("loginId", "admin@example.invalid", "password", "Password!2026"),
            Map.of(), Map.of()));

        assertEquals("PASSWORD_MUST_CHANGE", answer.get("status").asString());
        assertTrue(answer.get("mustChangePassword").asBoolean());
        assertEquals(0, answer.get("expiresIn").asLong());
        assertFalse(answer.has("accessToken"));
        assertFalse(answer.has("mfaChallengeToken"));
    }

    @Test
    void theSecondStepOfALoginIsTriedOnlyForASixDigitCode() {
        when(authFlow.mfaVerify(any())).thenReturn(new LoginResult(LoginStatus.COMPLETE, "access-token",
            3600L, null, 42L, "Platform Admin", "admin@example.invalid", "PLATFORM_SUPER_ADMIN",
            List.of("PLATFORM_SUPER_ADMIN"), List.of("platform:tenant:read", "platform:audit:read"), false, false));
        Map<String, Object> request = Map.of("mfaChallengeToken", "challenge-token", "totpCode", "123456");

        List<Object> bodies = new ArrayList<>(List.of(with(request, "mfaChallengeToken", null),
            with(request, "mfaChallengeToken", "  "), with(request, "totpCode", null), with(request, "loginId", "x")));
        for (Object code : List.of("", "12345", "1234567", "12345a", "123456\n", " 123456", "１２３４５６", 123456)) {
            bodies.add(with(request, "totpCode", code));
        }
        for (Object body : bodies) {
            refused(LOGIN_TOTP, body, Map.of(), Map.of());
        }
        verify(authFlow, never()).mfaVerify(any());

        JsonNode answer = answer(call(LOGIN_TOTP, request, Map.of(), Map.of()));
        assertEquals("COMPLETE", answer.get("status").asString());
        assertEquals("access-token", answer.get("accessToken").asString());
        assertEquals(3600, answer.get("expiresIn").asLong());
        assertEquals(2, answer.get("permissions").size());
        assertFalse(answer.has("mfaChallengeToken"));
    }

    @Test
    void theQuotaTakesNoParameterAndIsAnsweredAsItsSchemaSays() {
        when(tenants.installationQuota()).thenReturn(new InstallationQuotaView("default", 3, 3, "OPEN_CORE_ACTIVE",
            null, false, "TENANT_QUOTA_EXCEEDED", OffsetDateTime.parse("2026-12-21T06:00:30Z")));
        Map<String, List<String>> caller = platformAdministrator(PermissionCode.PLATFORM_TENANT_READ);

        refused(QUOTA, null, Map.of("page", List.of("0")), caller);
        JsonNode answer = answer(call(QUOTA, null, Map.of(), caller));

        assertEquals("default", answer.get("installationId").asString());
        assertEquals(3, answer.get("quota").asInt());
        assertEquals(3, answer.get("used").asInt());
        assertFalse(answer.get("canCreateTenant").asBoolean());
        assertEquals("TENANT_QUOTA_EXCEEDED", answer.get("refusalReason").asString());
        assertTrue(answer.get("expiresAt").isNull());
        assertEquals(8, answer.size());
        verify(tenants, times(1)).installationQuota();
    }

    @Test
    void theConsolesAuditQueryIsReadAsItsSchemaSaysAndAnythingElseIsRefused() {
        PlatformAuditEntryView refusedInvitation = new PlatformAuditEntryView(373732940393353217L,
            "FIRST_OWNER_INVITATION_CREATED", 1001L, "platform-admin", "INVITATION", null, List.of(42L), false,
            "platform-operation", "platform-tenant.tenant_not_found", "0af7651916cd43dd8448eb211c80319c", null, null,
            "platform-audit", Instant.parse("2026-10-28T07:22:30Z"));
        when(audit.query(any())).thenReturn(new PlatformAuditPage(List.of(refusedInvitation), 45, 2, 20));
        Map<String, List<String>> caller = platformAdministrator(PermissionCode.PLATFORM_AUDIT_READ);

        for (Map<String, List<String>> query : List.of(Map.of("tenantId", List.of("910001")),
                Map.of("result", List.of("MAYBE")), Map.of("size", List.of("0")), Map.of("page", List.of("-1")),
                Map.of("sort", List.of("action,asc")), Map.of("actorIdentityId", List.of("someone")),
                Map.of("actorIdentityId", List.of("0")), Map.of("action", List.of("A".repeat(65))),
                Map.of("page", List.of("1", "2")))) {
            refused(AUDIT, null, query, caller);
        }
        verifyNoMoreInteractions(audit);

        // What the console sends: the page, its size, newest first, and the filters that are set.
        JsonNode answer = answer(call(AUDIT, null, Map.of("page", List.of("2"), "size", List.of("20"),
            "sort", List.of("createdAt,desc"), "action", List.of("FIRST_OWNER_INVITATION_CREATED"),
            "result", List.of("FAILURE")), caller));

        verify(audit).query(new PlatformAuditQuery(2, 20, "FIRST_OWNER_INVITATION_CREATED", null, null, null, false));
        assertEquals(45, answer.get("totalElements").asLong());
        assertEquals(3, answer.get("totalPages").asInt());
        assertTrue(answer.get("last").asBoolean());
        JsonNode entry = answer.get("content").get(0);
        assertEquals("373732940393353217", entry.get("id").asString());
        assertEquals("FAILURE", entry.get("result").asString());
        assertEquals("42", entry.get("tenantId").asString());
        assertEquals("platform-tenant.tenant_not_found", entry.get("errorCode").asString());
        assertEquals("2026-10-28T07:22:30Z", entry.get("createdAt").asString());
        assertFalse(entry.has("actorUsername"), "the actor is shown by identity id only (D8)");
    }

    private Object call(String endpointId, Object body, Map<String, List<String>> query,
            Map<String, List<String>> caller) {
        OperationalModuleDescriptor.EndpointDeclaration endpoint = descriptor.endpoints().get(endpointId);
        return dispatcher.invoke(endpoint.method(), endpoint.path(), bodyOf(body), query, caller, NO_TRACE);
    }

    private void refused(String endpointId, Object body, Map<String, List<String>> query,
            Map<String, List<String>> caller) {
        assertThrows(EndpointRequestInvalidException.class, () -> call(endpointId, body, query, caller),
            () -> endpointId + " with " + body + " and " + query);
    }

    /** The answer of a handler: the runtime has checked it against the response schema. */
    private static JsonNode answer(Object result) {
        EndpointResponse response = assertInstanceOf(EndpointResponse.class, result,
            "a handler's answer, which the runtime checked against its schema");
        assertEquals(200, response.status());
        return assertInstanceOf(JsonNode.class, response.body());
    }

    private static Map<String, Object> with(Map<String, Object> request, String field, Object value) {
        Map<String, Object> changed = new LinkedHashMap<>(request);
        if (value == null) {
            changed.remove(field);
        } else {
            changed.put(field, value);
        }
        return changed;
    }

    private static Map<String, List<String>> platformAdministrator(String permission) {
        return Map.of(
            "x-actor-id", List.of("1001"),
            "x-auth-token-role", List.of("platform-admin"),
            "x-auth-token-type", List.of("access"),
            "x-auth-token-scope", List.of("PLATFORM"),
            "x-auth-permission", List.of(permission));
    }

    /** The {@code $id} of the schema file a reference names, or {@code null} when the class path has none. */
    private String schemaId(String schemaRef) {
        String prefix = "brix://schemas/";
        if (schemaRef == null || !schemaRef.startsWith(prefix)) {
            return null;
        }
        String resource = "META-INF/brix/schemas/" + schemaRef.substring(prefix.length()) + ".json";
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(resource)) {
            JsonNode id = in == null ? null : JSON.readTree(in).get("$id");
            return id == null ? null : id.asString();
        } catch (IOException unreadable) {
            throw new UncheckedIOException(unreadable);
        }
    }

    private EndpointHandler<?, ?> handler(OperationalModuleDescriptor.EndpointDeclaration endpoint) {
        OperationalHandlerFactory<? extends EndpointHandler<?, ?>> factory = factories.get(endpoint.handlerId());
        assertTrue(factory != null, () -> endpoint.endpointId() + " has no handler bound to " + endpoint.handlerId());
        return factory.create(new Context());
    }

    private Map<String, OperationalHandlerFactory<? extends EndpointHandler<?, ?>>> factories() {
        Map<String, OperationalHandlerFactory<? extends EndpointHandler<?, ?>>> bound = new HashMap<>();
        new PlatformAdminOperationalModule().configure(new OperationalBootstrapContext() {
            @Override
            public void bindEndpointHandlerFactory(String handlerId,
                    OperationalHandlerFactory<? extends EndpointHandler<?, ?>> factory) {
                bound.put(handlerId, factory);
            }

            @Override
            public void bindTaskFactory(String handlerId, OperationalHandlerFactory<? extends ManagedTask> factory) {
            }
        });
        return bound;
    }

    private DefaultPluginEndpointDispatcher dispatcher() {
        List<EndpointRoute> routes = new ArrayList<>();
        for (String endpointId : NINE) {
            OperationalModuleDescriptor.EndpointDeclaration endpoint = descriptor.endpoints().get(endpointId);
            EndpointContract contract = endpoint.contract();
            routes.add(new EndpointRoute(descriptor.identity().moduleId(), endpointId, endpoint.method(),
                endpoint.path(), endpoint.accessPolicy(), handler(endpoint),
                new EndpointContract(contract.requestSchemaRef(), contract.responseSchemaRef(), contract.status(),
                    contract.timeoutPolicyRef())));
        }
        DefaultPluginEndpointDispatcher result = new DefaultPluginEndpointDispatcher(Duration.ofSeconds(5));
        result.replaceSnapshot(routes);
        return result;
    }

    /** The owners this test plays, and a mock for any other contract a handler asks for. */
    private final class Context implements OperationalContext {

        @Override
        public OperationalModuleIdentity moduleIdentity() {
            return new OperationalModuleIdentity("platform-admin", "3.2.0", "platform-commons");
        }

        @Override
        public RuntimeOperationalView runtimeView() {
            return new RuntimeOperationalView() {
                @Override
                public long entryGeneration() {
                    return 1L;
                }

                @Override
                public boolean ready() {
                    return true;
                }

                @Override
                public Set<String> requiredModuleIds() {
                    return Set.of("platform-admin");
                }
            };
        }

        @Override
        public <C> C requireInternalContract(Class<C> contractType) {
            Object owner = owners.get(contractType);
            return contractType.cast(owner != null ? owner : mock(contractType));
        }
    }
}
