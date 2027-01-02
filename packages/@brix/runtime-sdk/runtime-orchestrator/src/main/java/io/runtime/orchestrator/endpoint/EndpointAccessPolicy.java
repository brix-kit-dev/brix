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
package io.runtime.orchestrator.endpoint;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import io.runtime.orchestrator.persistence.TenantAccessPolicy;
import io.runtime.sdk.capability.JwtIssuerCapability.AuthenticationContext;

/**
 * Who may call one manifest-declared endpoint, on which data and in which tenant. The Dispatcher enforces it before the
 * handler runs.
 *
 * <p>The policy is built only from the {@code authentication}, {@code authorization} and {@code tenantContext} sections
 * of the endpoint's declaration. Every reference in them names one of the policies below. A name the runtime does not
 * know, a field that is left out and two policies that do not go together stop the host at startup; nothing stands in
 * for them (root BRX-RS-MANIFEST-017, MANIFEST-018; standard-link plan D300).</p>
 *
 * <p>{@code authorization.permissions} is the only source of permission IDs checked against the verified principal. An
 * endpoint without permissions says why it needs none: its resource policy is {@link ResourcePolicy#PUBLIC_DATA} or
 * {@link ResourcePolicy#REQUEST_CREDENTIAL}.</p>
 *
 * <p>{@code authentication.stepUp} asks that the caller has proven lately who they are (root BRX-RS-SECURITY-015):
 * the platform's administrators with their passkey, the staff of a tenant with both of their factors. Nobody else is
 * asked yet.</p>
 *
 * @param authentication declared authentication mode
 * @param tokenPolicy the token the endpoint takes
 * @param stepUp what the caller has proven lately; empty when a login of any age will do
 * @param permissions permission IDs the verified principal must hold
 * @param decision combination rule for {@code permissions}; empty when there are none
 * @param resourcePolicy what decides on which data the caller may act
 * @param tenantContext declared tenant context mode
 * @param tenantSourcePolicy registered cross-tenant policy that supplies the tenant of an entry
 *        without a tenant context ({@code tenantContext.sourcePolicyRef}, multi-tenant §6.4)
 * @author Runtime SDK Team
 * @since 3.2.0
 */
public record EndpointAccessPolicy(
        AuthenticationMode authentication,
        TokenPolicy tokenPolicy,
        Optional<StepUp> stepUp,
        Set<String> permissions,
        Optional<PermissionDecision> decision,
        ResourcePolicy resourcePolicy,
        TenantContextMode tenantContext,
        Optional<TenantAccessPolicy> tenantSourcePolicy) {

    /** The tenant source of an entry with a tenant context: the verified token. */
    static final String AUTHENTICATED_TENANT = "authenticated-tenant";

    /**
     * Validates the policy and defensively copies the permission set.
     */
    public EndpointAccessPolicy {
        authentication = Objects.requireNonNull(authentication, "authentication must not be null");
        tokenPolicy = Objects.requireNonNull(tokenPolicy, "tokenPolicy must not be null");
        stepUp = Objects.requireNonNull(stepUp, "stepUp must not be null");
        Objects.requireNonNull(permissions, "permissions must not be null");
        for (String permission : permissions) {
            if (permission == null || permission.isBlank()) {
                throw new IllegalArgumentException("authorization.permissions must not contain blank values");
            }
        }
        permissions = Set.copyOf(permissions);
        decision = Objects.requireNonNull(decision, "decision must not be null");
        resourcePolicy = Objects.requireNonNull(resourcePolicy, "resourcePolicy must not be null");
        tenantContext = Objects.requireNonNull(tenantContext, "tenantContext must not be null");
        tenantSourcePolicy = Objects.requireNonNull(tenantSourcePolicy, "tenantSourcePolicy must not be null");
        if (tokenPolicy.mode() != authentication) {
            throw new IllegalArgumentException("authentication.policyRef '" + tokenPolicy.value()
                + "' requires authentication.mode=" + tokenPolicy.mode().value());
        }
        if (stepUp.isPresent()) {
            requireStepUpOf(tokenPolicy, stepUp.get());
        }
        if (decision.isPresent() == permissions.isEmpty()) {
            throw new IllegalArgumentException(
                "authorization.permissions and authorization.decision are declared together");
        }
        if (permissions.isEmpty() == (resourcePolicy == ResourcePolicy.GRANTED_SCOPE)) {
            throw new IllegalArgumentException("authorization.resourcePolicyRef '" + resourcePolicy.value() + "' "
                + (permissions.isEmpty() ? "needs authorization.permissions"
                    : "is for an endpoint without authorization.permissions"));
        }
        if (!resourcePolicy.goesWith(tokenPolicy)) {
            throw new IllegalArgumentException("authorization.resourcePolicyRef '" + resourcePolicy.value()
                + "' does not go with authentication.policyRef '" + tokenPolicy.value() + "'; it goes with "
                + resourcePolicy.tokenPolicies());
        }
        if (tenantContext == TenantContextMode.REQUIRED && tokenPolicy.tenantTokenRole().isEmpty()) {
            throw new IllegalArgumentException("tenantContext.mode=required requires authentication.policyRef "
                + "'tenant-actor' or 'tenant-subject'");
        }
        if (tenantContext == TenantContextMode.FORBIDDEN && tokenPolicy.tenantTokenRole().isPresent()) {
            throw new IllegalArgumentException("tenantContext.mode=forbidden does not go with "
                + "authentication.policyRef '" + tokenPolicy.value()
                + "': its tokens always carry a tenant, so the endpoint would refuse every call");
        }
        if (Set.of(TokenPolicy.PLATFORM_TOKEN, TokenPolicy.IDENTITY_TOKEN, TokenPolicy.BOOTSTRAP_SETUP)
                .contains(tokenPolicy) && tenantContext != TenantContextMode.FORBIDDEN) {
            // super-admin BRX-SA-AUTH-001 and BRX-SA-BOOT-004, multi-tenant BRX-TENANT-ENTRY-005: no such caller has a
            // tenant context.
            throw new IllegalArgumentException("authentication.policyRef '" + tokenPolicy.value()
                + "' requires tenantContext.mode=forbidden");
        }
        if (tenantSourcePolicy.isPresent() && tenantContext != TenantContextMode.FORBIDDEN) {
            throw new IllegalArgumentException("tenantContext.mode=" + tenantContext.value()
                + " takes its tenant from the verified token; a cross-tenant policy cannot replace it");
        }
        if (tenantSourcePolicy.filter(TenantAccessPolicy::keyBoundByRuntime).isPresent()) {
            throw new IllegalArgumentException("tenantContext.sourcePolicyRef '" + tenantSourcePolicy.get().id()
                + "' is not for endpoints: the runtime binds its key elsewhere (multi-tenant §6.4)");
        }
    }

    /**
     * Builds a policy from the raw manifest or descriptor sections of an
     * endpoint declaration.
     *
     * @param authentication {@code authentication} section
     * @param authorization {@code authorization} section
     * @param tenantContext {@code tenantContext} section
     * @return validated policy
     * @throws IllegalArgumentException when a section or a field is missing or names
     *         something the runtime does not know
     */
    public static EndpointAccessPolicy fromDeclaration(
            Map<String, ?> authentication,
            Map<String, ?> authorization,
            Map<String, ?> tenantContext) {
        String decision = text(authorization, "authorization", "decision");
        TenantContextMode tenantMode = TenantContextMode.fromValue(text(tenantContext, "tenantContext", "mode"));
        return new EndpointAccessPolicy(
            AuthenticationMode.fromValue(text(authentication, "authentication", "mode")),
            TokenPolicy.fromValue(text(authentication, "authentication", "policyRef")),
            stepUp(authentication),
            permissions(authorization),
            decision.isEmpty() ? Optional.empty() : Optional.of(PermissionDecision.fromValue(decision)),
            ResourcePolicy.fromValue(text(authorization, "authorization", "resourcePolicyRef")),
            tenantMode,
            tenantSourcePolicy(tenantMode, text(tenantContext, "tenantContext", "sourcePolicyRef")));
    }

    /**
     * Returns this policy for an endpoint of one method, which both kinds of endpoint declaration ask for. Public data
     * is only read without a permission: whoever changes it needs one (multi-tenant BRX-TENANT-AUTHZ-011).
     *
     * @param method HTTP method of the endpoint
     * @return this policy
     * @throws IllegalArgumentException when the policy is not for the method
     */
    public EndpointAccessPolicy forMethod(String method) {
        if (resourcePolicy == ResourcePolicy.PUBLIC_DATA && !"GET".equals(method)) {
            throw new IllegalArgumentException("authorization.resourcePolicyRef '" + resourcePolicy.value()
                + "' is for a GET, not for a " + method
                + ": an endpoint that changes public data asks for a permission");
        }
        return this;
    }

    /** Each is asked for what everybody of their kind signs in with, and for as long as it counts (identity-auth §12). */
    private static void requireStepUpOf(TokenPolicy tokenPolicy, StepUp asked) {
        StepUp takes = switch (tokenPolicy) {
            case PLATFORM_TOKEN ->
                new StepUp(AuthenticationContext.PHISHING_RESISTANT, EndpointPolicies.STEP_UP_PLATFORM);
            case TENANT_ACTOR -> new StepUp(AuthenticationContext.TWO_FACTORS, EndpointPolicies.STEP_UP_STAFF);
            default -> throw new IllegalArgumentException("authentication.policyRef '" + tokenPolicy.value()
                + "' does not take authentication.stepUp; '" + TokenPolicy.PLATFORM_TOKEN.value() + "' and '"
                + TokenPolicy.TENANT_ACTOR.value() + "' do");
        };
        if (!asked.equals(takes)) {
            throw new IllegalArgumentException("authentication.policyRef '" + tokenPolicy.value()
                + "' takes authentication.stepUp with acr '" + takes.acr() + "' and maxAgePolicyRef '"
                + takes.maxAgePolicyRef() + "', not with acr '" + asked.acr() + "' and maxAgePolicyRef '"
                + asked.maxAgePolicyRef() + "'");
        }
    }

    private static Optional<StepUp> stepUp(Map<String, ?> authentication) {
        Object declared = authentication == null ? null : authentication.get("stepUp");
        if (declared == null) {
            return Optional.empty();
        }
        if (!(declared instanceof Map<?, ?> fields)) {
            throw new IllegalArgumentException("authentication.stepUp must be a section");
        }
        Map<String, Object> section = new LinkedHashMap<>();
        fields.forEach((name, value) -> section.put(String.valueOf(name), value));
        return Optional.of(new StepUp(text(section, "authentication.stepUp", "acr"),
            text(section, "authentication.stepUp", "maxAgePolicyRef")));
    }

    private static Optional<TenantAccessPolicy> tenantSourcePolicy(TenantContextMode mode, String reference) {
        if (mode != TenantContextMode.FORBIDDEN) {
            if (!AUTHENTICATED_TENANT.equals(reference)) {
                throw new IllegalArgumentException("tenantContext.mode=" + mode.value() + " takes its tenant from the "
                    + "verified token, so tenantContext.sourcePolicyRef is '" + AUTHENTICATED_TENANT + "', not '"
                    + reference + "'");
            }
            return Optional.empty();
        }
        if (reference.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(TenantAccessPolicy.byId(reference).orElseThrow(() -> new IllegalArgumentException(
            "tenantContext.sourcePolicyRef '" + reference + "' is not a registered cross-tenant access "
                + "(multi-tenant §6.4)")));
    }

    /**
     * Returns whether the Dispatcher must see a Runtime-verified principal
     * before the handler runs.
     *
     * @return {@code true} for {@code authentication.mode=required}
     */
    public boolean requiresVerifiedPrincipal() {
        return authentication == AuthenticationMode.REQUIRED;
    }

    /**
     * Returns whether a caller with these permissions may call the endpoint.
     *
     * @param granted permission IDs of the verified principal
     * @return {@code true} when it holds what the endpoint declares, or the endpoint declares none
     */
    boolean permits(Set<String> granted) {
        return decision.isEmpty() || decision.get().satisfiedBy(permissions, granted);
    }

    private static String text(Map<String, ?> section, String sectionName, String field) {
        if (section == null) {
            return "";
        }
        Object value = section.get(field);
        if (value == null) {
            return "";
        }
        if (!(value instanceof CharSequence)) {
            throw new IllegalArgumentException(sectionName + "." + field + " must be a string");
        }
        return value.toString();
    }

    private static Set<String> permissions(Map<String, ?> authorization) {
        Object value = authorization == null ? null : authorization.get("permissions");
        if (value == null) {
            return Set.of();
        }
        if (!(value instanceof Collection<?> values)) {
            throw new IllegalArgumentException("authorization.permissions must be a list of permission IDs");
        }
        Set<String> result = new LinkedHashSet<>();
        for (Object permission : values) {
            if (!(permission instanceof CharSequence) || permission.toString().isBlank()) {
                throw new IllegalArgumentException("authorization.permissions must contain permission IDs");
            }
            result.add(permission.toString());
        }
        return result;
    }

    /**
     * What a caller has proven lately, declared by {@code authentication.stepUp} (root BRX-RS-SECURITY-015). The
     * Dispatcher answers {@code auth.step_up_required} to whoever has not; they confirm who they are, and the call is
     * sent again.
     *
     * @param acr how strongly at least: {@code brix:aal2-phr}, a passkey or a hardware security key, or
     *        {@code brix:aal2}, two factors
     * @param maxAgePolicyRef how long ago at most: {@value EndpointPolicies#STEP_UP_PLATFORM} or
     *        {@value EndpointPolicies#STEP_UP_STAFF}, whose lengths the host's security profile sets
     */
    public record StepUp(String acr, String maxAgePolicyRef) {

        /**
         * Checks that the runtime knows both.
         */
        public StepUp {
            if (!AuthenticationContext.PHISHING_RESISTANT.equals(acr)
                    && !AuthenticationContext.TWO_FACTORS.equals(acr)) {
                throw new IllegalArgumentException("authentication.stepUp.acr '" + acr + "' is neither "
                    + AuthenticationContext.PHISHING_RESISTANT + " nor " + AuthenticationContext.TWO_FACTORS);
            }
            maxAgePolicyRef = EndpointPolicies.stepUp(maxAgePolicyRef);
        }

        /**
         * Returns whether a login of this level is strong enough. A passkey is two factors, too.
         *
         * @param proven the level that the caller's verified token names
         * @return {@code true} for the level asked for and a stronger one
         */
        boolean metBy(String proven) {
            return acr.equals(proven) || AuthenticationContext.PHISHING_RESISTANT.equals(proven);
        }
    }

    /**
     * Declared {@code authentication.mode}.
     */
    public enum AuthenticationMode {
        /** A Runtime-verified principal is required before the handler runs. */
        REQUIRED("required"),
        /** An entry without a verified principal, which {@link ApprovedOpenEndpoints} must list. */
        ANONYMOUS("anonymous");

        private final String value;

        AuthenticationMode(String value) {
            this.value = value;
        }

        /**
         * Returns the manifest value.
         *
         * @return manifest value
         */
        public String value() {
            return value;
        }

        static AuthenticationMode fromValue(String value) {
            if (value.isEmpty()) {
                throw new IllegalArgumentException("authentication.mode is required");
            }
            for (AuthenticationMode mode : values()) {
                if (mode.value.equals(value)) {
                    return mode;
                }
            }
            throw new IllegalArgumentException("Unsupported authentication.mode '" + value + "'");
        }
    }

    /**
     * The token an endpoint takes, declared by {@code authentication.policyRef}. Each policy belongs to one
     * {@link AuthenticationMode}.
     */
    public enum TokenPolicy {
        /** None: the platform has approved the endpoint without a verified caller. */
        APPROVED_ANONYMOUS("approved-anonymous", AuthenticationMode.ANONYMOUS),
        /** Formal platform access token: role {@code platform-admin}, type {@code access}, scope {@code PLATFORM}. */
        PLATFORM_TOKEN("platform-token", AuthenticationMode.REQUIRED),
        /** Tenant management API: only actor access tokens (role and scope {@code actor}). */
        TENANT_ACTOR("tenant-actor", AuthenticationMode.REQUIRED),
        /** Tenant end-user API: only subject access tokens (role and scope {@code subject}). */
        TENANT_SUBJECT("tenant-subject", AuthenticationMode.REQUIRED),
        /**
         * The identity a login transaction has just verified and that has chosen no tenant yet: the short-lived
         * identity token, type and scope {@code identity}, which carries no permission and names no role, so the role
         * is not asked for (multi-tenant BRX-TENANT-ENTRY-005).
         */
        IDENTITY_TOKEN("identity-token", AuthenticationMode.REQUIRED),
        /**
         * The bootstrap entries of a platform operational module (super-admin 4.0.1 §6, BRX-SA-BOOT-004): only the
         * short-lived bootstrap session, role {@code bootstrap}, type {@code BOOTSTRAP_SETUP}, scope
         * {@code BOOTSTRAP}. Its principal is the session (standard-link plan point 10b-7a, D96).
         */
        BOOTSTRAP_SETUP("bootstrap-setup", AuthenticationMode.REQUIRED);

        private static final String ACCESS_TOKEN = "access";

        private static final String IDENTITY = "identity";

        private final String value;
        private final AuthenticationMode mode;

        TokenPolicy(String value, AuthenticationMode mode) {
            this.value = value;
            this.mode = mode;
        }

        /**
         * Returns the manifest value.
         *
         * @return manifest value
         */
        public String value() {
            return value;
        }

        /**
         * Returns the authentication mode the policy belongs to.
         *
         * @return the mode
         */
        public AuthenticationMode mode() {
            return mode;
        }

        /**
         * Returns whether a verified token is acceptable for this policy.
         *
         * @param tokenRole verified token role, or {@code null}
         * @param tokenType verified token type, or {@code null}
         * @param tokenScope verified token scope, or {@code null}
         * @return {@code true} when the token class matches; a policy without a verified token matches none
         */
        public boolean accepts(String tokenRole, String tokenType, String tokenScope) {
            return switch (this) {
                case APPROVED_ANONYMOUS -> false;
                case IDENTITY_TOKEN -> IDENTITY.equals(tokenType) && IDENTITY.equals(tokenScope);
                // super-admin 4.0.1 SA-7: a bootstrap session is valid only for the bootstrap entries.
                case BOOTSTRAP_SETUP -> "bootstrap".equals(tokenRole)
                    && "BOOTSTRAP_SETUP".equals(tokenType)
                    && "BOOTSTRAP".equals(tokenScope);
                case PLATFORM_TOKEN -> "platform-admin".equals(tokenRole)
                    && ACCESS_TOKEN.equals(tokenType)
                    && "PLATFORM".equals(tokenScope);
                case TENANT_ACTOR, TENANT_SUBJECT -> ACCESS_TOKEN.equals(tokenType)
                    && tenantTokenRole().orElseThrow().equals(tokenRole)
                    && tokenRole.equals(tokenScope);
            };
        }

        /**
         * Returns the only tenant token role this policy admits. A token of that role always carries its tenant.
         *
         * @return {@code actor} for {@link #TENANT_ACTOR}, {@code subject} for
         *         {@link #TENANT_SUBJECT}, empty for every other policy
         */
        public Optional<String> tenantTokenRole() {
            return switch (this) {
                case TENANT_ACTOR -> Optional.of("actor");
                case TENANT_SUBJECT -> Optional.of("subject");
                default -> Optional.empty();
            };
        }

        static TokenPolicy fromValue(String value) {
            for (TokenPolicy policy : values()) {
                if (policy.value.equals(value)) {
                    return policy;
                }
            }
            throw new IllegalArgumentException("Unsupported authentication.policyRef '" + value + "'");
        }
    }

    /**
     * What decides on which data the caller may act, declared by {@code authorization.resourcePolicyRef}. Each policy
     * goes with the tokens it makes sense for.
     */
    public enum ResourcePolicy {
        /**
         * The scope of the permissions the caller holds. The Dispatcher hands it to the handler, and the resource owner
         * applies it to its own queries: the tenant's data or the caller's own (multi-tenant BRX-TENANT-AUTHZ-006). A
         * platform permission is not limited to a tenant's data.
         */
        GRANTED_SCOPE("granted-scope", TokenPolicy.PLATFORM_TOKEN, TokenPolicy.TENANT_ACTOR,
            TokenPolicy.TENANT_SUBJECT, TokenPolicy.BOOTSTRAP_SETUP),
        /**
         * Data its owner shows to everybody, never personal data. End users and anonymous callers read it with a GET
         * and without a permission; staff use a management endpoint that declares one, and so does whoever changes the
         * data (multi-tenant BRX-TENANT-AUTHZ-011).
         */
        PUBLIC_DATA("public-data", TokenPolicy.APPROVED_ANONYMOUS, TokenPolicy.TENANT_SUBJECT),
        /**
         * The credential the request itself carries, such as a one-time invitation token: the data owner checks it and
         * acts on what it was issued for, nothing else.
         */
        REQUEST_CREDENTIAL("request-credential", TokenPolicy.APPROVED_ANONYMOUS, TokenPolicy.IDENTITY_TOKEN);

        private final String value;
        private final Set<TokenPolicy> tokenPolicies;

        ResourcePolicy(String value, TokenPolicy... tokenPolicies) {
            this.value = value;
            this.tokenPolicies = Set.of(tokenPolicies);
        }

        /**
         * Returns the manifest value.
         *
         * @return manifest value
         */
        public String value() {
            return value;
        }

        boolean goesWith(TokenPolicy tokenPolicy) {
            return tokenPolicies.contains(tokenPolicy);
        }

        private Set<String> tokenPolicies() {
            return tokenPolicies.stream().map(TokenPolicy::value).collect(Collectors.toCollection(TreeSet::new));
        }

        static ResourcePolicy fromValue(String value) {
            for (ResourcePolicy policy : values()) {
                if (policy.value.equals(value)) {
                    return policy;
                }
            }
            throw new IllegalArgumentException("Unsupported authorization.resourcePolicyRef '" + value + "'");
        }
    }

    /**
     * Declared {@code authorization.decision}.
     */
    public enum PermissionDecision {
        /** Every declared permission is required. */
        ALL("all"),
        /** At least one declared permission is required. */
        ANY("any");

        private final String value;

        PermissionDecision(String value) {
            this.value = value;
        }

        /**
         * Returns whether the granted permissions satisfy the declared ones.
         *
         * @param required declared permission IDs
         * @param granted permission IDs of the verified principal
         * @return {@code true} when the decision is satisfied
         */
        public boolean satisfiedBy(Set<String> required, Set<String> granted) {
            return this == ALL
                ? granted.containsAll(required)
                : required.stream().anyMatch(granted::contains);
        }

        static PermissionDecision fromValue(String value) {
            for (PermissionDecision decision : values()) {
                if (decision.value.equals(value)) {
                    return decision;
                }
            }
            throw new IllegalArgumentException("Unsupported authorization.decision '" + value + "'");
        }
    }

    /**
     * Declared {@code tenantContext.mode}.
     */
    public enum TenantContextMode {
        /** The verified principal must carry a tenant context. */
        REQUIRED("required"),
        /** A tenant context may or may not be present. */
        OPTIONAL("optional"),
        /** The invocation must not carry a tenant context. */
        FORBIDDEN("forbidden");

        private final String value;

        TenantContextMode(String value) {
            this.value = value;
        }

        /**
         * Returns the manifest value.
         *
         * @return manifest value
         */
        public String value() {
            return value;
        }

        static TenantContextMode fromValue(String value) {
            if (value.isEmpty()) {
                throw new IllegalArgumentException("tenantContext.mode is required");
            }
            for (TenantContextMode mode : values()) {
                if (mode.value.equals(value)) {
                    return mode;
                }
            }
            throw new IllegalArgumentException("Unsupported tenantContext.mode '" + value + "'");
        }
    }
}
