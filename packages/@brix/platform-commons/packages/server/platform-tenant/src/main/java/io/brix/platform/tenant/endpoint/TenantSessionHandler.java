package io.brix.platform.tenant.endpoint;

import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import io.runtime.sdk.plugin.AccessScope;
import io.runtime.sdk.plugin.EndpointInvocation;
import io.runtime.sdk.plugin.TypedEndpointHandler;

/**
 * Describes the calling staff member's current tenant context: tenant, member and the
 * effective permissions the Runtime grant table gives its verified role (multi-tenant 5.1
 * {@code BRX-TENANT-AUTHZ-009}). The BFF session endpoint returns this set to the tenant
 * console; the handler only relays what the Dispatcher computed and never derives
 * permissions itself.
 *
 * <p>The request takes no parameters and the answer is checked against
 * {@code brix://schemas/platform-tenant/tenant-session/1.0.0} (standard-link plan L7.9).</p>
 *
 * <p>The runtime refuses a call without a tenant context, and one whose tenant role grants no
 * {@code tenant:profile:read}, before the handler runs (root BRX-RS-MANIFEST-022). The handler only checks that as
 * invariants: a call it gets without either is the platform's own error, answered 500 {@code platform.unknown}
 * (standard-link queue item 39, 39c, D263).</p>
 */
public final class TenantSessionHandler implements TypedEndpointHandler<Object, TenantSessionDto> {

    @Override
    public CompletionStage<TenantSessionDto> handle(EndpointInvocation<Object> invocation) {
        String tenantId = invocation.tenantId().orElseThrow(() -> new IllegalStateException(
                "The runtime handed the tenant session no tenant context, which the endpoint requires"));
        String memberType = invocation.access().tenantRoleType().orElseThrow(() -> new IllegalStateException(
                "The runtime handed the tenant session no tenant role, without which its permission is not granted"));
        Map<String, String> scopes = new TreeMap<>();
        for (Map.Entry<String, AccessScope> entry : invocation.access().effectivePermissions().entrySet()) {
            scopes.put(entry.getKey(), entry.getValue().name());
        }
        return CompletableFuture.completedFuture(new TenantSessionDto(tenantId,
                invocation.access().tenantRefId().orElse(null), memberType, scopes.keySet().stream().toList(), scopes));
    }
}
