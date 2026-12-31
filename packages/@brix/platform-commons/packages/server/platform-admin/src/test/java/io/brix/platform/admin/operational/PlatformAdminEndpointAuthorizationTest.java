package io.brix.platform.admin.operational;

import static io.brix.platform.admin.TestEndpointCalls.NO_TRACE;
import static io.brix.platform.admin.TestEndpointCalls.bodyOf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import io.brix.platform.admin.TestEndpointCalls;
import io.brix.platform.auth.PlatformPermissions;
import io.brix.platform.auth.api.PermissionCode;
import io.brix.platform.auth.api.RoleCode;
import io.brix.platform.identity.internal.PlatformBootstrapAdministration;
import io.runtime.orchestrator.endpoint.ApprovedOpenEndpoints;
import io.runtime.orchestrator.endpoint.DefaultPluginEndpointDispatcher;
import io.runtime.orchestrator.endpoint.EndpointAccessDeniedException;
import io.runtime.orchestrator.endpoint.EndpointAccessPolicy;
import io.runtime.orchestrator.endpoint.EndpointContract;
import io.runtime.orchestrator.endpoint.EndpointDispatchException;
import io.runtime.orchestrator.endpoint.EndpointResponse;
import io.runtime.orchestrator.endpoint.EndpointRoute;
import io.runtime.orchestrator.endpoint.EndpointRouteDeclaration;
import io.runtime.orchestrator.endpoint.TenantGrantTable;
import io.runtime.orchestrator.operational.OperationalModuleDescriptor;
import io.runtime.orchestrator.operational.OperationalModuleDescriptorLoader;
import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.EndpointInvocation;
import tools.jackson.databind.JsonNode;

/**
 * Runs the shipped {@code platform-operational.yaml} through the L2B Dispatcher
 * and proves that every unauthorized call to {@code /api/platform/**} is
 * rejected before its handler.
 */
class PlatformAdminEndpointAuthorizationTest {

    /** Each endpoint's permission, all from the super-admin catalog (standard-link plan queue item 18, D157). */
    private static final Map<String, String> CATALOG_PERMISSIONS = Map.ofEntries(
        Map.entry("platform.admins.list.v1", PermissionCode.PLATFORM_ADMIN_READ),
        Map.entry("platform.admins.create.v1", PermissionCode.PLATFORM_ADMIN_CREATE),
        Map.entry("platform.admins.revoke.v1", PermissionCode.PLATFORM_ADMIN_REVOKE),
        Map.entry("platform.admins.reset-password.v1", PermissionCode.PLATFORM_ADMIN_RESET_PASSWORD),
        Map.entry("platform.tenants.list.v1", PermissionCode.PLATFORM_TENANT_READ),
        Map.entry("platform.license.quota.v1", PermissionCode.PLATFORM_TENANT_READ),
        Map.entry("platform.tenants.create.v1", PermissionCode.PLATFORM_TENANT_CREATE),
        Map.entry("platform.tenants.first-owner-invitations.create.v1", PermissionCode.PLATFORM_TENANT_FIRST_OWNER_INVITE),
        Map.entry("platform.tenants.first-owner-invitations.current.v1", PermissionCode.PLATFORM_TENANT_FIRST_OWNER_INVITE),
        Map.entry("platform.tenants.first-owner-invitations.resend.v1", PermissionCode.PLATFORM_TENANT_FIRST_OWNER_INVITE),
        Map.entry("platform.tenants.first-owner-invitations.revoke.v1", PermissionCode.PLATFORM_TENANT_FIRST_OWNER_INVITE),
        Map.entry("platform.audit-logs.list.v1", PermissionCode.PLATFORM_AUDIT_READ),
        Map.entry("platform.messages.list.v1", PermissionCode.PLATFORM_MESSAGE_READ),
        Map.entry("platform.messages.get.v1", PermissionCode.PLATFORM_MESSAGE_READ),
        Map.entry("platform.messages.payload.v1", PermissionCode.PLATFORM_MESSAGE_READ_PAYLOAD));

    /**
     * The list of super-admin BRX-SA-AUTH-007: whoever calls one of these has proven at most five minutes ago who they
     * are. It names the invitations of a tenant's first owner in words. Point 21 of identity-auth M1 slice 4.
     */
    private static final Set<String> CONFIRMED_LATELY = Set.of(
        "POST /api/platform/admins",
        "PATCH /api/platform/admins/{}/revoke",
        "POST /api/platform/admins/{}/reset-password",
        "POST /api/platform/tenants",
        "PATCH /api/platform/tenants/{}/status",
        "GET /api/platform/messages/{}/payload",
        "POST /api/platform/tenants/{}/first-owner-invitations",
        "POST /api/platform/tenants/{}/first-owner-invitations/resend",
        "DELETE /api/platform/tenants/{}/first-owner-invitations/{}");

    /** Those of the list that nobody has built yet. Whoever builds one takes it out, and declares what the list asks. */
    private static final Set<String> NOT_BUILT = Set.of("PATCH /api/platform/tenants/{}/status");

    /** All the others that an administrator calls: they show what the console shows anyway, and change nothing. */
    private static final Set<String> WITHOUT_CONFIRMING = Set.of(
        "GET /api/platform/admins",
        "GET /api/platform/tenants",
        "GET /api/platform/license/quota",
        "GET /api/platform/tenants/{}/first-owner-invitations/current",
        "GET /api/platform/audit-logs",
        "GET /api/platform/messages",
        "GET /api/platform/messages/{}");

    private static final List<String> SUPER_ADMIN_PERMISSIONS =
        PlatformPermissions.defaultPermissionsFor(RoleCode.PLATFORM_SUPER_ADMIN);

    /** super-admin 4.0.1 §6: the one entry whose caller is the BOOTSTRAP_SETUP session (point 10b-7a). */
    private static final String ANY_REQUEST = "brix://schemas/test-authorization/any-request/1.0.0";
    private static final String ANY_ANSWER = "brix://schemas/test-authorization/any-answer/1.0.0";
    private static final String CREATE_FIRST_ADMIN = "platform.bootstrap.create-first-admin.v1";
    private static final String BOOTSTRAP_CREATE_PERMISSION = "bootstrap:create-first-admin";
    /** The permissions the identity owner gives every bootstrap session. */
    private static final List<String> BOOTSTRAP_SESSION_PERMISSIONS =
        PlatformBootstrapAdministration.SESSION_PERMISSIONS;

    private final OperationalModuleDescriptor descriptor = descriptor();
    private final Map<String, AtomicInteger> handled = new LinkedHashMap<>();
    private final DefaultPluginEndpointDispatcher dispatcher = dispatcher();

    @Test
    void everyAuthenticatedEndpointRequiresPlatformTokenAndItsCatalogPermission() {
        Map<String, String> declared = new LinkedHashMap<>();
        for (OperationalModuleDescriptor.EndpointDeclaration endpoint : descriptor.endpoints().values()) {
            EndpointAccessPolicy policy = endpoint.accessPolicy();
            assertEquals(EndpointAccessPolicy.TenantContextMode.FORBIDDEN, policy.tenantContext(),
                endpoint.endpointId());
            if (policy.requiresVerifiedPrincipal() && CREATE_FIRST_ADMIN.equals(endpoint.endpointId())) {
                assertEquals(EndpointAccessPolicy.TokenPolicy.BOOTSTRAP_SETUP, policy.tokenPolicy());
                assertEquals(Set.of(BOOTSTRAP_CREATE_PERMISSION), policy.permissions());
            } else if (policy.requiresVerifiedPrincipal()) {
                assertEquals(EndpointAccessPolicy.TokenPolicy.PLATFORM_TOKEN, policy.tokenPolicy(),
                    endpoint.endpointId());
                assertEquals(1, policy.permissions().size(), endpoint.endpointId());
                declared.put(endpoint.endpointId(), policy.permissions().iterator().next());
            } else {
                assertTrue(policy.permissions().isEmpty(), endpoint.endpointId());
            }
        }

        assertEquals(CATALOG_PERMISSIONS, declared);
    }

    /**
     * Super-admin BRX-SA-AUTH-006: every permission an endpoint names is in the versioned catalog {@link PermissionCode},
     * read here by reflection rather than copied, so an ID outside the catalog fails even when the table above names it
     * too (standard-link plan queue item 18, D160). The bootstrap entry is the one exception: its caller is the bootstrap
     * session, whose permissions the security profile sets (super-admin §7).
     */
    @Test
    void everyEndpointNamesOnlyCatalogPermissions() throws IllegalAccessException {
        Set<String> catalog = catalog();
        List<String> outside = new ArrayList<>();
        int platformTokenEndpoints = 0;
        for (OperationalModuleDescriptor.EndpointDeclaration endpoint : descriptor.endpoints().values()) {
            EndpointAccessPolicy policy = endpoint.accessPolicy();
            if (policy.tokenPolicy() == EndpointAccessPolicy.TokenPolicy.BOOTSTRAP_SETUP) {
                continue;
            }
            if (policy.tokenPolicy() == EndpointAccessPolicy.TokenPolicy.PLATFORM_TOKEN) {
                platformTokenEndpoints++;
                assertEquals(1, policy.permissions().size(), endpoint.endpointId() + " names one permission");
            }
            for (String permission : policy.permissions()) {
                if (!catalog.contains(permission)) {
                    outside.add(endpoint.endpointId() + " -> " + permission);
                }
            }
        }
        assertEquals(List.of(), outside, "endpoint permissions outside PermissionCode");
        assertEquals(CATALOG_PERMISSIONS.size(), platformTokenEndpoints, "Platform Token endpoints checked");
    }

    /**
     * Root BRX-RS-SECURITY-001, S-1; standard-link plan D300: the host does not start with an endpoint open to whoever
     * calls it that the platform's list lacks. An entry of the list that no endpoint has left would approve one nobody
     * looked at, so both are the same.
     */
    @Test
    void itsOpenEndpointsAreTheOnesThePlatformApproved() {
        Set<EndpointRouteDeclaration> open = descriptor.endpoints().values().stream()
            .filter(endpoint -> !endpoint.accessPolicy().requiresVerifiedPrincipal())
            .map(endpoint -> new EndpointRouteDeclaration(descriptor.identity().moduleId(), endpoint.endpointId(),
                endpoint.method(), endpoint.path(), endpoint.accessPolicy().authentication()))
            .collect(Collectors.toSet());

        assertEquals(ApprovedOpenEndpoints.all(), open);
    }

    @Test
    void formalSuperAdministratorIsGrantedEveryDeclaredPermission() throws IllegalAccessException {
        assertTrue(SUPER_ADMIN_PERMISSIONS.containsAll(CATALOG_PERMISSIONS.values()));
        assertTrue(catalog().containsAll(SUPER_ADMIN_PERMISSIONS), "and only catalog permissions");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("authenticatedEndpointIds")
    void unauthorizedCallsAreRejectedBeforeTheHandler(String endpointId) {
        String permission = CATALOG_PERMISSIONS.get(endpointId);
        List<String> allPermissions = SUPER_ADMIN_PERMISSIONS;
        List<String> allButRequired = SUPER_ADMIN_PERMISSIONS.stream()
            .filter(granted -> !granted.equals(permission))
            .toList();

        assertDenied(endpointId, 401, EndpointAccessDeniedException.AUTHENTICATION_REQUIRED, Map.of());
        assertDenied(endpointId, 403, EndpointAccessDeniedException.TOKEN_NOT_ACCEPTED,
            caller(null, "platform-admin", "mfa_challenge", "PLATFORM", allPermissions));
        assertDenied(endpointId, 403, EndpointAccessDeniedException.TOKEN_NOT_ACCEPTED,
            caller(null, "bootstrap", "BOOTSTRAP_SETUP", "BOOTSTRAP", allPermissions));
        assertDenied(endpointId, 403, EndpointAccessDeniedException.TOKEN_NOT_ACCEPTED,
            caller(null, null, "identity", "identity", List.of()));
        assertDenied(endpointId, 403, EndpointAccessDeniedException.TOKEN_NOT_ACCEPTED,
            caller("42", "actor", "access", "actor", allPermissions));
        assertDenied(endpointId, 403, EndpointAccessDeniedException.TOKEN_NOT_ACCEPTED,
            caller("42", "subject", "access", "subject", allPermissions));
        assertDenied(endpointId, 403, EndpointAccessDeniedException.TENANT_CONTEXT_FORBIDDEN,
            caller("42", "platform-admin", "access", "PLATFORM", allPermissions));
        assertDenied(endpointId, 403, EndpointAccessDeniedException.PERMISSION_DENIED,
            caller(null, "platform-admin", "access", "PLATFORM", allButRequired));
        assertDenied(endpointId, 403, EndpointAccessDeniedException.PERMISSION_DENIED,
            caller(null, "platform-admin", "access", "PLATFORM", List.of()));
        assertEquals(0, handled.get(endpointId).get());

        assertEquals("handled:" + endpointId,
            invoke(endpointId, administrator(Instant.now())));
        assertEquals(1, handled.get(endpointId).get());
    }

    /**
     * Super-admin BRX-SA-AUTH-007, root BRX-RS-SECURITY-015: a session of hours, however often it was renewed, does
     * none of these until the administrator has used their passkey again, and the handler never hears of it.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("authenticatedEndpointIds")
    void whatIsOnTheListIsDoneOnlyByWhoConfirmedLatelyWhoTheyAre(String endpointId) {
        Map<String, List<String>> signedInLongAgo = administrator(Instant.now().minus(Duration.ofHours(11)));

        if (CONFIRMED_LATELY.contains(listed(descriptor.endpoints().get(endpointId)))) {
            assertDenied(endpointId, 401, "auth.step_up_required", signedInLongAgo);
            assertDenied(endpointId, 401, "auth.step_up_required",
                administrator(Instant.now().minus(Duration.ofMinutes(5)).minusSeconds(1)));
            assertEquals(0, handled.get(endpointId).get());
        } else {
            assertEquals("handled:" + endpointId, invoke(endpointId, signedInLongAgo));
        }
    }

    /**
     * Whoever adds an endpoint for administrators decides whether they confirm who they are, also when it only shows
     * something: it is on neither list until then. One that is built is no longer among those that are not.
     */
    @Test
    void everyEndpointOfAnAdministratorIsOnOneOfTheTwoLists() {
        Set<String> ofAdministrators = descriptor.endpoints().values().stream()
            .filter(endpoint -> endpoint.accessPolicy().tokenPolicy() == EndpointAccessPolicy.TokenPolicy.PLATFORM_TOKEN)
            .map(PlatformAdminEndpointAuthorizationTest::listed).collect(Collectors.toSet());
        Set<String> listed = new HashSet<>(CONFIRMED_LATELY);
        listed.removeAll(NOT_BUILT);
        listed.addAll(WITHOUT_CONFIRMING);

        assertEquals(listed, ofAdministrators);
    }

    /** An endpoint as the list writes it, whatever its path variables are called. */
    private static String listed(OperationalModuleDescriptor.EndpointDeclaration endpoint) {
        return endpoint.method() + " " + endpoint.path().replaceAll("\\{[^/]+}", "{}");
    }

    @Test
    void publicPlatformEntriesStayReachableWithoutPlatformToken() {
        Set<String> publicEndpoints = descriptor.endpoints().values().stream()
            .filter(endpoint -> !endpoint.accessPolicy().requiresVerifiedPrincipal())
            .map(OperationalModuleDescriptor.EndpointDeclaration::endpointId)
            .collect(Collectors.toCollection(HashSet::new));

        assertEquals(Set.of("platform.bootstrap.status.v1"), publicEndpoints);
        for (String endpointId : publicEndpoints) {
            assertEquals("handled:" + endpointId, invoke(endpointId, Map.of()));
        }
    }

    /**
     * Platform administrators sign in and set up at the identity protocol surface, with a passkey (super-admin §6,
     * §15.5). The older login with a password and TOTP answers nobody any more, nor does its setup: not even a caller
     * who has every permission.
     */
    @Test
    void theOlderLoginAndItsSetupAreGone() {
        Map<String, List<String>> administrator =
            caller(null, "platform-admin", "access", "PLATFORM", SUPER_ADMIN_PERMISSIONS);
        for (Map.Entry<String, String> older : List.of(
                Map.entry("POST", "/api/platform/auth/login"),
                Map.entry("POST", "/api/platform/auth/login/totp"),
                Map.entry("GET", "/api/platform/auth/setup/validate"),
                Map.entry("POST", "/api/platform/auth/setup/totp/init"),
                Map.entry("POST", "/api/platform/auth/setup/complete"))) {
            for (Map<String, List<String>> anybody : List.of(Map.<String, List<String>>of(), administrator)) {
                // Not a refusal: the host answers it 404, like any address that nobody serves.
                assertEquals(EndpointDispatchException.class, assertThrows(EndpointDispatchException.class,
                    () -> dispatcher.invoke(older.getKey(), older.getValue(), bodyOf(Map.of()), Map.of(), anybody,
                        NO_TRACE), older.toString()).getClass(), older.toString());
            }
        }
        assertEquals(List.of(), descriptor.endpoints().values().stream()
            .map(OperationalModuleDescriptor.EndpointDeclaration::path)
            .filter(path -> path.startsWith("/api/platform/auth")).toList());
    }

    @Test
    void aTenantContextIsRefusedBeforeThePublicEntriesHandlersToo() {
        // Every platform entry forbids a tenant context, and the runtime refuses it before the handler even where it
        // asks for no token; the entries that ask for one are covered above. The handlers' own checks for it are
        // invariants (standard-link queue item 39, 39d, D263).
        Map<String, List<String>> tenantOnly = Map.of("x-tenant-id", List.of("42"));
        List<String> publicEntries = descriptor.endpoints().values().stream()
            .filter(endpoint -> !endpoint.accessPolicy().requiresVerifiedPrincipal())
            .map(OperationalModuleDescriptor.EndpointDeclaration::endpointId)
            .toList();
        assertEquals(1, publicEntries.size(), publicEntries.toString());
        for (String endpointId : publicEntries) {
            assertDenied(endpointId, 403, EndpointAccessDeniedException.TENANT_CONTEXT_FORBIDDEN, tenantOnly);
        }
        handled.forEach((endpointId, count) -> assertEquals(0, count.get(), endpointId));
    }

    @Test
    void theFirstAdministratorIsCreatedOnlyForTheBootstrapSession() {
        // super-admin 4.0.1 §6, BRX-SA-BOOT-004, SA-7; standard-link plan point 10b-7a (D96, D97, D98).
        List<String> everything = new ArrayList<>(SUPER_ADMIN_PERMISSIONS);
        everything.addAll(BOOTSTRAP_SESSION_PERMISSIONS);

        assertDenied(CREATE_FIRST_ADMIN, 401, EndpointAccessDeniedException.AUTHENTICATION_REQUIRED, Map.of());
        assertDenied(CREATE_FIRST_ADMIN, 403, EndpointAccessDeniedException.TOKEN_NOT_ACCEPTED,
            caller(null, "platform-admin", "access", "PLATFORM", everything));
        assertDenied(CREATE_FIRST_ADMIN, 403, EndpointAccessDeniedException.TOKEN_NOT_ACCEPTED,
            caller(null, "platform-admin", "mfa_challenge", "PLATFORM", everything));
        assertDenied(CREATE_FIRST_ADMIN, 403, EndpointAccessDeniedException.TOKEN_NOT_ACCEPTED,
            caller(null, null, "identity", "identity", everything));
        assertDenied(CREATE_FIRST_ADMIN, 403, EndpointAccessDeniedException.TOKEN_NOT_ACCEPTED,
            caller("42", "actor", "access", "actor", everything));
        assertDenied(CREATE_FIRST_ADMIN, 403, EndpointAccessDeniedException.TENANT_CONTEXT_FORBIDDEN,
            caller("42", "bootstrap", "BOOTSTRAP_SETUP", "BOOTSTRAP", BOOTSTRAP_SESSION_PERMISSIONS));
        assertDenied(CREATE_FIRST_ADMIN, 403, EndpointAccessDeniedException.PERMISSION_DENIED,
            caller(null, "bootstrap", "BOOTSTRAP_SETUP", "BOOTSTRAP", List.of("bootstrap:status")));
        assertEquals(0, handled.get(CREATE_FIRST_ADMIN).get());

        assertEquals("handled:" + CREATE_FIRST_ADMIN,
            invoke(CREATE_FIRST_ADMIN, caller(null, "bootstrap", "BOOTSTRAP_SETUP", "BOOTSTRAP",
                BOOTSTRAP_SESSION_PERMISSIONS)));
        assertEquals(1, handled.get(CREATE_FIRST_ADMIN).get());
    }

    static Stream<String> authenticatedEndpointIds() {
        return CATALOG_PERMISSIONS.keySet().stream().sorted();
    }

    private void assertDenied(String endpointId, int status, String errorCode, Map<String, List<String>> caller) {
        EndpointAccessDeniedException denied = assertThrows(
            EndpointAccessDeniedException.class,
            () -> invoke(endpointId, caller),
            endpointId + " " + caller);
        assertEquals(status, denied.status(), endpointId + " " + caller);
        assertEquals(errorCode, denied.errorCode(), endpointId + " " + caller);
    }

    private Object invoke(String endpointId, Map<String, List<String>> caller) {
        OperationalModuleDescriptor.EndpointDeclaration endpoint = descriptor.endpoints().get(endpointId);
        String path = endpoint.path().replaceAll("\\{[^/]+}", "7");
        EndpointResponse answer = dispatcher.invoke(endpoint.method(), path, bodyOf(Map.of()),
            Map.of(), caller, NO_TRACE);
        return answer.body().asString();
    }

    private DefaultPluginEndpointDispatcher dispatcher() {
        List<EndpointRoute> routes = new ArrayList<>();
        for (OperationalModuleDescriptor.EndpointDeclaration endpoint : descriptor.endpoints().values()) {
            AtomicInteger counter = new AtomicInteger();
            handled.put(endpoint.endpointId(), counter);
            routes.add(new EndpointRoute(
                descriptor.identity().moduleId(),
                endpoint.endpointId(),
                endpoint.method(),
                endpoint.path(),
                endpoint.accessPolicy(),
                // Convergence list point 45k-2b-3: a class that names its request type; the runtime starts no lambda.
                new EndpointHandler<JsonNode, Object>() {
                    @Override
                    public CompletionStage<Object> handle(EndpointInvocation<JsonNode> invocation) {
                        counter.incrementAndGet();
                        return CompletableFuture.completedFuture("handled:" + endpoint.endpointId());
                    }
                },
                // Who may call is the subject, not what: any request, and an answer with a body to read.
                new EndpointContract(ANY_REQUEST, ANY_ANSWER, 200)));
        }
        DefaultPluginEndpointDispatcher result = TestEndpointCalls.dispatcher();
        result.replaceSnapshot(routes, TenantGrantTable.empty());
        return result;
    }

    /** The IDs {@link PermissionCode} declares: its static String fields (a coverage agent's synthetic field aside). */
    private static Set<String> catalog() throws IllegalAccessException {
        Set<String> ids = new HashSet<>();
        for (Field field : PermissionCode.class.getDeclaredFields()) {
            if (!field.isSynthetic() && Modifier.isStatic(field.getModifiers()) && field.getType() == String.class) {
                ids.add((String) field.get(null));
            }
        }
        return ids;
    }

    private static OperationalModuleDescriptor descriptor() {
        return new OperationalModuleDescriptorLoader().load(
            PlatformAdminEndpointAuthorizationTest.class.getClassLoader().getResource(
                OperationalModuleDescriptorLoader.DESCRIPTOR_RESOURCE));
    }

    /** An administrator with every permission, who used their passkey at this time. */
    private static Map<String, List<String>> administrator(Instant confirmedAt) {
        return TestEndpointCalls.administrator(confirmedAt, SUPER_ADMIN_PERMISSIONS);
    }

    private static Map<String, List<String>> caller(
            String tenantId,
            String tokenRole,
            String tokenType,
            String tokenScope,
            List<String> permissions) {
        Map<String, List<String>> headers = new LinkedHashMap<>();
        headers.put("x-actor-id", List.of("1001"));
        if (tenantId != null) {
            headers.put("x-tenant-id", List.of(tenantId));
        }
        if (tokenRole != null) {
            headers.put("x-auth-token-role", List.of(tokenRole));
        }
        headers.put("x-auth-token-type", List.of(tokenType));
        headers.put("x-auth-token-scope", List.of(tokenScope));
        if (!permissions.isEmpty()) {
            headers.put("x-auth-permission", List.copyOf(permissions));
        }
        return Map.copyOf(headers);
    }
}
