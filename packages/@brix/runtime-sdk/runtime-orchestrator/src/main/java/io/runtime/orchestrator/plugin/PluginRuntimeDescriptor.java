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
package io.runtime.orchestrator.plugin;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import io.runtime.orchestrator.endpoint.EndpointAccessPolicy;
import io.runtime.orchestrator.endpoint.EndpointContract;
import io.runtime.orchestrator.endpoint.TenantGrantTable;
import io.runtime.sdk.capability.registry.CapabilityDescriptor;
import io.runtime.sdk.capability.registry.CapabilityRegistry;
import io.runtime.sdk.event.EventReliability;
import io.runtime.sdk.plugin.PluginIdentity;

/**
 * Runtime-internal plugin descriptor resolved from a plugin manifest.
 *
 * <p>This descriptor is intentionally L2B internal. Plugins receive only
 * {@link io.runtime.sdk.plugin.PluginContext}; Host code receives only bootstrap
 * state. Each declaration is complete: it has every field the manifest's JSON Schema
 * requires of it (root BRX-RS-MANIFEST-017, MANIFEST-025), so the runtime never has to
 * guess what a missing one means.</p>
 *
 * @author Runtime SDK Team
 * @since 3.0.10
 */
public final class PluginRuntimeDescriptor {

    private final PluginIdentity identity;
    private final String version;
    private final Set<String> requiredCapabilities;
    private final Set<String> optionalCapabilities;
    private final Map<String, EndpointDeclaration> endpoints;
    private final Map<String, String> endpointIdsByHandler;
    private final List<PermissionDeclaration> permissions;
    private final Set<String> queryHandlers;
    private final Set<String> commandHandlers;
    private final DataDeclaration data;
    private final Map<String, EventPublication> eventPublications;
    private final Map<String, EventSubscription> eventSubscriptions;
    private final Map<String, ProvidedCommand> providedCommands;
    private final Map<String, ConsumedCommand> consumedCommands;
    private final Map<String, ProvidedQuery> providedQueries;
    private final Map<String, ConsumedQuery> consumedQueries;
    private final Map<String, ProvidedInternalContract> providedInternalContracts;
    private final Map<String, ProvidedTask> providedTasks;
    private final Map<String, io.runtime.orchestrator.external.ExternalServiceDeclaration> externalServices;

    private PluginRuntimeDescriptor(Builder builder) {
        this.identity = builder.identity;
        this.version = builder.version;
        this.requiredCapabilities = Set.copyOf(builder.requiredCapabilities);
        this.optionalCapabilities = Set.copyOf(builder.optionalCapabilities);
        this.endpoints = Map.copyOf(builder.endpoints);
        this.endpointIdsByHandler = Map.copyOf(builder.endpointIdsByHandler);
        this.permissions = List.copyOf(builder.permissions);
        this.queryHandlers = handlerIds(builder.providedQueries.values(), ProvidedQuery::handlerId);
        this.commandHandlers = handlerIds(builder.providedCommands.values(), ProvidedCommand::handlerId);
        this.data = builder.data;
        this.eventPublications = Map.copyOf(builder.eventPublications);
        this.eventSubscriptions = Map.copyOf(builder.eventSubscriptions);
        this.providedCommands = Map.copyOf(builder.providedCommands);
        this.consumedCommands = Map.copyOf(builder.consumedCommands);
        this.providedQueries = Map.copyOf(builder.providedQueries);
        this.consumedQueries = Map.copyOf(builder.consumedQueries);
        this.providedInternalContracts = Map.copyOf(builder.providedInternalContracts);
        this.providedTasks = Map.copyOf(builder.providedTasks);
        this.externalServices = Map.copyOf(builder.externalServices);
    }

    /**
     * Creates a descriptor builder.
     *
     * @param pluginId plugin identifier from the manifest
     * @param version plugin version from the manifest
     * @return descriptor builder
     */
    public static Builder builder(String pluginId, String version) {
        return new Builder(new PluginIdentity(pluginId), requireText(version, "version"));
    }

    /**
     * Returns plugin identity.
     *
     * @return plugin identity
     */
    public PluginIdentity identity() {
        return identity;
    }

    /**
     * Returns the plugin manifest version.
     *
     * @return plugin version
     */
    public String version() {
        return version;
    }

    /**
     * Returns required capability declarations.
     *
     * @return immutable required capability declarations
     */
    public Set<String> requiredCapabilities() {
        return requiredCapabilities;
    }

    /**
     * Returns optional capability declarations.
     *
     * @return immutable optional capability declarations
     */
    public Set<String> optionalCapabilities() {
        return optionalCapabilities;
    }

    /**
     * Returns whether the requested capability type is declared as required.
     *
     * @param capabilityType capability contract type
     * @param registry capability registry used for descriptor aliases
     * @return true when manifest declarations match the capability type
     */
    public boolean isRequiredCapability(Class<?> capabilityType, CapabilityRegistry registry) {
        return matches(requiredCapabilities, capabilityType, registry);
    }

    /**
     * Returns whether the requested capability type is declared as optional.
     *
     * @param capabilityType capability contract type
     * @param registry capability registry used for descriptor aliases
     * @return true when manifest declarations match the capability type
     */
    public boolean isOptionalCapability(Class<?> capabilityType, CapabilityRegistry registry) {
        return matches(optionalCapabilities, capabilityType, registry);
    }

    /**
     * Validates that a manifest endpoint id is declared.
     *
     * @param id endpoint id
     */
    public void requireEndpoint(String id) {
        requireDeclared("endpoint", id, endpoints.keySet());
    }

    /**
     * Returns the endpoint a handler id serves: the endpoint whose route names that {@code handlerId}, or the
     * endpoint of that id when no route names it (root BRX-RS-MANIFEST-011 binds endpoints by handler id).
     *
     * @param handlerId handler id, or endpoint id
     * @return the endpoint id
     */
    public String requireEndpointOfHandler(String handlerId) {
        String endpointId = endpointIdsByHandler.getOrDefault(handlerId, handlerId);
        requireDeclared("endpoint", endpointId, endpoints.keySet());
        return endpointId;
    }

    /**
     * Returns endpoint declarations keyed by manifest endpoint id.
     *
     * @return immutable endpoint declarations
     */
    public Map<String, EndpointDeclaration> endpointDeclarations() {
        return endpoints;
    }

    /**
     * Returns the permission catalog entries declared by the manifest, in declaration order.
     *
     * @return immutable permission declarations with their default tenant grants
     */
    public List<PermissionDeclaration> permissionDeclarations() {
        return permissions;
    }

    /**
     * Returns plugin data declaration used by startup policy gates.
     *
     * @return data declaration, possibly empty
     */
    public DataDeclaration data() {
        return data;
    }

    /**
     * Validates that a manifest query handler id is declared.
     *
     * @param id query handler id
     */
    public void requireQueryHandler(String id) {
        requireDeclared("query handler", id, queryHandlers);
    }

    /**
     * Validates that a manifest command handler id is declared.
     *
     * @param id command handler id
     */
    public void requireCommandHandler(String id) {
        requireDeclared("command handler", id, commandHandlers);
    }

    /**
     * Validates that a manifest event handler id is declared.
     *
     * @param id event handler id
     */
    public void requireEventHandler(String id) {
        requireDeclared("event handler", id, eventSubscriptions.keySet());
    }

    /**
     * Returns manifest-declared published events keyed by event id.
     *
     * @return immutable event publication declarations
     */
    public Map<String, EventPublication> eventPublications() {
        return eventPublications;
    }

    /**
     * Returns manifest-declared event subscriptions keyed by handler id.
     *
     * @return immutable event subscription declarations
     */
    public Map<String, EventSubscription> eventSubscriptions() {
        return eventSubscriptions;
    }

    /**
     * Returns the commands the plugin provides, by command type (root BRX-RS-MESSAGE-010).
     *
     * @return immutable provided commands
     */
    public Map<String, ProvidedCommand> providedCommands() {
        return providedCommands;
    }

    /**
     * Returns the commands the plugin submits, by command type.
     *
     * @return immutable consumed commands
     */
    public Map<String, ConsumedCommand> consumedCommands() {
        return consumedCommands;
    }

    /**
     * Returns the tasks the plugin provides, by handler id (root BRX-RS-MANIFEST-025; standard-link plan L6.2).
     *
     * @return immutable provided tasks
     */
    public Map<String, ProvidedTask> providedTasks() {
        return providedTasks;
    }

    /**
     * Returns the external services the plugin calls, by id (root BRX-RS-ERROR-014; standard-link plan L8.2).
     *
     * @return immutable external service declarations
     */
    public Map<String, io.runtime.orchestrator.external.ExternalServiceDeclaration> externalServices() {
        return externalServices;
    }

    /**
     * Returns the queries the plugin provides, by query type and major version, such as
     * {@code sample-shipping.find-shipment#1} (root BRX-RS-MANIFEST-025).
     *
     * @return immutable provided queries
     */
    public Map<String, ProvidedQuery> providedQueries() {
        return providedQueries;
    }

    /**
     * Returns the queries the plugin calls, by query type.
     *
     * @return immutable consumed queries
     */
    public Map<String, ConsumedQuery> consumedQueries() {
        return consumedQueries;
    }

    /**
     * Returns internal contracts provided by this plugin artifact.
     *
     * @return immutable internal contract declarations keyed by contract id
     */
    public Map<String, ProvidedInternalContract> providedInternalContracts() {
        return providedInternalContracts;
    }

    /**
     * Validates that a manifest task handler id is declared.
     *
     * @param id task handler id
     */
    public void requireTask(String id) {
        requireDeclared("managed task", id, providedTasks.keySet());
    }

    private boolean matches(Set<String> declarations, Class<?> capabilityType, CapabilityRegistry registry) {
        if (capabilityType == null) {
            return false;
        }
        if (declarations.contains(capabilityType.getName()) || declarations.contains(capabilityType.getSimpleName())) {
            return true;
        }
        if (registry == null) {
            return false;
        }
        return registry.getDescriptor(capabilityType)
            .map(descriptor -> matchesDescriptor(declarations, descriptor))
            .orElse(false);
    }

    private static boolean matchesDescriptor(Set<String> declarations, CapabilityDescriptor descriptor) {
        return declarations.contains(descriptor.getName())
            || declarations.stream().anyMatch(descriptor.getAliases()::contains);
    }

    private void requireDeclared(String kind, String id, Set<String> declarations) {
        if (id == null || id.isBlank()) {
            throw new PluginRuntimeException("Plugin '" + identity.pluginId()
                + "' attempted to bind a blank " + kind + " id");
        }
        if (!declarations.contains(id)) {
            throw new PluginRuntimeException("Plugin '" + identity.pluginId()
                + "' attempted to bind undeclared " + kind + " '" + id + "'");
        }
    }

    private static <T> Set<String> handlerIds(Collection<T> declarations, Function<T, String> handlerId) {
        return declarations.stream().map(handlerId).collect(Collectors.toUnmodifiableSet());
    }

    /** The version a {@code brix://schemas/.../<version>} reference ends with, blank when it has none. */
    private static String versionOf(String schemaRef) {
        int slash = schemaRef.lastIndexOf('/');
        return slash < 0 ? "" : schemaRef.substring(slash + 1);
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value.trim();
    }

    /**
     * Mutable builder for {@link PluginRuntimeDescriptor}.
     */
    public static final class Builder {

        private final PluginIdentity identity;
        private final String version;
        private final Set<String> requiredCapabilities = new LinkedHashSet<>();
        private final Set<String> optionalCapabilities = new LinkedHashSet<>();
        private final Map<String, EndpointDeclaration> endpoints = new LinkedHashMap<>();
        private final Map<String, String> endpointIdsByHandler = new LinkedHashMap<>();
        private final List<PermissionDeclaration> permissions = new ArrayList<>();
        private DataDeclaration data = new DataDeclaration("", "", "");
        private final Map<String, EventPublication> eventPublications = new LinkedHashMap<>();
        private final Map<String, EventSubscription> eventSubscriptions = new LinkedHashMap<>();
        private final Map<String, ProvidedCommand> providedCommands = new LinkedHashMap<>();
        private final Map<String, ProvidedTask> providedTasks = new LinkedHashMap<>();
        private final Map<String, io.runtime.orchestrator.external.ExternalServiceDeclaration> externalServices =
            new LinkedHashMap<>();
        private final Map<String, ConsumedCommand> consumedCommands = new LinkedHashMap<>();
        private final Map<String, ProvidedQuery> providedQueries = new LinkedHashMap<>();
        private final Map<String, ConsumedQuery> consumedQueries = new LinkedHashMap<>();
        private final Map<String, ProvidedInternalContract> providedInternalContracts = new LinkedHashMap<>();

        private Builder(PluginIdentity identity, String version) {
            this.identity = identity;
            this.version = version;
        }

        /**
         * Adds required capability declarations.
         *
         * @param declarations manifest capability names
         * @return this builder
         */
        public Builder requiredCapabilities(Collection<String> declarations) {
            requiredCapabilities.addAll(declarations);
            return this;
        }

        /**
         * Adds optional capability declarations.
         *
         * @param declarations manifest capability names
         * @return this builder
         */
        public Builder optionalCapabilities(Collection<String> declarations) {
            optionalCapabilities.addAll(declarations);
            return this;
        }

        /**
         * Declares an endpoint; its handler id is bound in {@code configure()}.
         *
         * @param endpoint the declaration
         * @return this builder
         * @throws PluginRuntimeException when another endpoint names the same handler
         */
        public Builder endpoint(EndpointDeclaration endpoint) {
            String previous = endpointIdsByHandler.putIfAbsent(endpoint.handlerId(), endpoint.id());
            if (previous != null && !previous.equals(endpoint.id())) {
                throw new PluginRuntimeException("Plugin '" + identity.pluginId() + "' names handler '"
                    + endpoint.handlerId() + "' for both endpoint '" + previous + "' and endpoint '" + endpoint.id()
                    + "'");
            }
            endpoints.put(endpoint.id(), endpoint);
            return this;
        }

        /**
         * Adds a permission catalog entry with its default tenant grants.
         *
         * @param id permission id
         * @param grants declared grants, validated when the Host builds its grant table
         * @return this builder
         */
        public Builder permission(String id, List<TenantGrantTable.Grant> grants) {
            permissions.add(new PermissionDeclaration(id, grants));
            return this;
        }

        /**
         * Adds plugin data ownership metadata.
         *
         * @param storageId storage id
         * @param outbox canonical outbox table
         * @param inbox canonical inbox table
         * @return this builder
         */
        public Builder data(String storageId, String outbox, String inbox) {
            this.data = new DataDeclaration(storageId, outbox, inbox);
            return this;
        }

        /**
         * Declares a command the plugin provides; its handler id is bound in {@code configure()}.
         *
         * @param command the declaration
         * @return this builder
         */
        public Builder providedCommand(ProvidedCommand command) {
            providedCommands.put(command.commandType(), command);
            return this;
        }

        /**
         * Declares a command the plugin submits.
         *
         * @param command the declaration
         * @return this builder
         */
        public Builder consumedCommand(ConsumedCommand command) {
            consumedCommands.put(command.commandType(), command);
            return this;
        }

        /**
         * Declares a query the plugin provides; its handler id is bound in {@code configure()}.
         *
         * @param query the declaration
         * @return this builder
         */
        public Builder providedQuery(ProvidedQuery query) {
            providedQueries.put(query.key(), query);
            return this;
        }

        /**
         * Declares a query the plugin calls.
         *
         * @param query the declaration
         * @return this builder
         */
        public Builder consumedQuery(ConsumedQuery query) {
            consumedQueries.put(query.queryType(), query);
            return this;
        }

        /**
         * Declares an event type the plugin publishes.
         *
         * @param publication the declaration
         * @return this builder
         */
        public Builder eventPublication(EventPublication publication) {
            eventPublications.put(publication.id(), publication);
            return this;
        }

        /**
         * Declares an event type the plugin subscribes to; its handler id is bound in {@code configure()}.
         *
         * @param subscription the declaration
         * @return this builder
         */
        public Builder eventSubscription(EventSubscription subscription) {
            eventSubscriptions.put(subscription.handlerId(), subscription);
            return this;
        }

        /**
         * Declares an internal contract the plugin provides.
         *
         * @param contract the declaration
         * @return this builder
         */
        public Builder providedInternalContract(ProvidedInternalContract contract) {
            providedInternalContracts.put(contract.contractId(), contract);
            return this;
        }

        /**
         * Declares a task the plugin provides; its handler id is bound in {@code configure()}.
         *
         * @param task the declaration
         * @return this builder
         */
        public Builder providedTask(ProvidedTask task) {
            providedTasks.put(task.handlerId(), task);
            return this;
        }

        /**
         * Declares an external service the plugin calls (standard-link plan L8.2).
         *
         * @param service the declaration
         * @return this builder
         */
        public Builder externalService(io.runtime.orchestrator.external.ExternalServiceDeclaration service) {
            externalServices.put(Objects.requireNonNull(service, "service must not be null").id(), service);
            return this;
        }

        /**
         * Builds an immutable descriptor.
         *
         * @return descriptor
         */
        public PluginRuntimeDescriptor build() {
            return new PluginRuntimeDescriptor(this);
        }
    }

    /**
     * Manifest-declared endpoint (root BRX-RS-MANIFEST-017).
     *
     * @param id endpoint id
     * @param method HTTP method
     * @param path route path template
     * @param handlerId its handler id
     * @param accessPolicy declared access policy
     * @param contract request and response schemas, the success status, the deadline and how its results are replayed
     */
    public record EndpointDeclaration(String id, String method, String path, String handlerId,
            EndpointAccessPolicy accessPolicy, EndpointContract contract) {

        /**
         * Creates an endpoint declaration.
         */
        public EndpointDeclaration {
            id = requireText(id, "endpointId");
            method = requireText(method, "method");
            path = requireText(path, "path");
            handlerId = requireText(handlerId, "handlerId");
            Objects.requireNonNull(accessPolicy, "accessPolicy must not be null");
            Objects.requireNonNull(contract, "contract must not be null");
        }
    }

    /**
     * Manifest-declared permission catalog entry.
     *
     * @param id permission id
     * @param grants declared default grants to built-in tenant roles
     */
    public record PermissionDeclaration(String id, List<TenantGrantTable.Grant> grants) {

        /**
         * Creates a permission declaration.
         */
        public PermissionDeclaration {
            id = requireText(id, "permissionId");
            grants = List.copyOf(Objects.requireNonNull(grants, "grants must not be null"));
        }
    }

    /**
     * Manifest-declared data ownership metadata for reliable message gates. The section is optional, and so are its two
     * tables: each is blank when not declared.
     *
     * @param storageId immutable storage id
     * @param outbox canonical outbox table
     * @param inbox canonical inbox table
     */
    public record DataDeclaration(String storageId, String outbox, String inbox) {

        /**
         * Creates a data declaration.
         */
        public DataDeclaration {
            storageId = storageId == null ? "" : storageId.trim();
            outbox = outbox == null ? "" : outbox.trim();
            inbox = inbox == null ? "" : inbox.trim();
        }
    }

    /**
     * Manifest-declared published event contract.
     *
     * @param id event contract id
     * @param version schema version
     * @param reliability reliability policy
     * @param schemaRef the {@code brix://schemas/...} reference of its payload's schema
     */
    public record EventPublication(String id, String version, EventReliability reliability, String schemaRef) {

        /**
         * Creates an event publication declaration.
         */
        public EventPublication {
            id = requireText(id, "eventType");
            version = requireText(version, "version");
            Objects.requireNonNull(reliability, "reliability must not be null");
            schemaRef = requireText(schemaRef, "schemaRef");
        }

        /**
         * Returns whether this event requires durable outbox startup gates.
         *
         * @return true for CRITICAL and STANDARD
         */
        public boolean requiresPersistentDelivery() {
            return reliability == EventReliability.CRITICAL || reliability == EventReliability.STANDARD;
        }
    }

    /**
     * Manifest-declared event subscription contract.
     *
     * @param subscriptionId subscription id
     * @param eventType event contract id
     * @param schemaRange accepted schema range
     * @param handlerId handler id
     * @param retryPolicyRef retry policy reference
     * @param idempotencyPolicyRef idempotency policy reference
     * @param scopePolicyRef scope policy reference, such as a registered cross-tenant policy
     * @param timeoutPolicyRef timeout policy reference
     * @param concurrencyPolicyRef concurrency policy reference
     * @param publisherPolicyRef publisher policy reference: whose events the subscription takes
     */
    public record EventSubscription(
            String subscriptionId,
            String eventType,
            String schemaRange,
            String handlerId,
            String retryPolicyRef,
            String idempotencyPolicyRef,
            String scopePolicyRef,
            String timeoutPolicyRef,
            String concurrencyPolicyRef,
            String publisherPolicyRef) {

        /** The idempotency policy that records each delivered event in the owner's persistent inbox. */
        public static final String PERSISTENT_INBOX = "persistent-inbox";

        /**
         * The idempotency policy of a subscription that keeps no inbox, which only a BEST_EFFORT event type allows
         * (root BRX-RS-MANIFEST-025).
         */
        public static final String NO_DURABLE_IDEMPOTENCY = "no-durable-idempotency";

        /** The idempotency policies a subscription can name (root BRX-RS-MANIFEST-026). */
        public static final Set<String> IDEMPOTENCY_POLICIES = Set.of(PERSISTENT_INBOX, NO_DURABLE_IDEMPOTENCY);

        /**
         * Creates an event subscription declaration.
         */
        public EventSubscription {
            subscriptionId = requireText(subscriptionId, "subscriptionId");
            eventType = requireText(eventType, "eventType");
            schemaRange = requireText(schemaRange, "schemaRange");
            handlerId = requireText(handlerId, "handlerId");
            retryPolicyRef = requireText(retryPolicyRef, "retryPolicyRef");
            idempotencyPolicyRef = requireText(idempotencyPolicyRef, "idempotencyPolicyRef");
            scopePolicyRef = requireText(scopePolicyRef, "scopePolicyRef");
            timeoutPolicyRef = requireText(timeoutPolicyRef, "timeoutPolicyRef");
            concurrencyPolicyRef = requireText(concurrencyPolicyRef, "concurrencyPolicyRef");
            publisherPolicyRef = requireText(publisherPolicyRef, "publisherPolicyRef");
        }

        /**
         * Whether each delivered event is recorded in the owner's persistent inbox.
         *
         * @return {@code false} only for {@link #NO_DURABLE_IDEMPOTENCY}
         */
        public boolean persistentInbox() {
            return !NO_DURABLE_IDEMPOTENCY.equals(idempotencyPolicyRef);
        }
    }

    /**
     * A command the plugin provides. Its version is the version its request schema carries.
     *
     * @param commandType the command type
     * @param handlerId its handler id
     * @param retryPolicyRef retry policy reference
     * @param timeoutPolicyRef timeout policy reference
     * @param concurrencyPolicyRef concurrency policy reference
     * @param scopePolicyRef scope policy reference
     * @param accessPolicyRef access policy reference: who may send the command
     * @param idempotencyPolicyRef idempotency policy reference
     * @param requestSchemaRef the request schema the manifest declares, {@code brix://schemas/...}; a sender's
     *     generated request type carries exactly this schema when the owner runs on its host (root A-22, D169)
     */
    public record ProvidedCommand(String commandType, String handlerId, String retryPolicyRef,
            String timeoutPolicyRef, String concurrencyPolicyRef, String scopePolicyRef, String accessPolicyRef,
            String idempotencyPolicyRef, String requestSchemaRef) {

        /**
         * Creates the declaration.
         */
        public ProvidedCommand {
            commandType = requireText(commandType, "commandType");
            handlerId = requireText(handlerId, "handlerId");
            retryPolicyRef = requireText(retryPolicyRef, "retryPolicyRef");
            timeoutPolicyRef = requireText(timeoutPolicyRef, "timeoutPolicyRef");
            concurrencyPolicyRef = requireText(concurrencyPolicyRef, "concurrencyPolicyRef");
            scopePolicyRef = requireText(scopePolicyRef, "scopePolicyRef");
            accessPolicyRef = requireText(accessPolicyRef, "accessPolicyRef");
            idempotencyPolicyRef = requireText(idempotencyPolicyRef, "idempotencyPolicyRef");
            requestSchemaRef = requireText(requestSchemaRef, "request.schemaRef");
        }

        /**
         * Returns the contract version, the version of the request schema.
         *
         * @return {@code major.minor.patch}, or blank when the schema reference has none
         */
        public String version() {
            return versionOf(requestSchemaRef);
        }
    }

    /**
     * A task the plugin provides (root BRX-RS-MANIFEST-025, DATA-028; standard-link plan L6.2).
     *
     * @param taskId the task id
     * @param handlerId its handler id
     * @param scopePolicyRef scope policy reference
     * @param executionIdentityPolicyRef execution identity policy reference
     * @param triggerPolicyRef trigger policy reference, such as {@code every:PT1H}
     * @param timeoutPolicyRef timeout policy reference
     * @param concurrencyPolicyRef concurrency policy reference
     * @param retryPolicyRef retry policy reference
     * @param idempotencyPolicyRef idempotency policy reference
     * @param transaction the unit of work: {@code required}, {@code read-only} or {@code none}
     */
    public record ProvidedTask(String taskId, String handlerId, String scopePolicyRef, String executionIdentityPolicyRef,
            String triggerPolicyRef, String timeoutPolicyRef, String concurrencyPolicyRef, String retryPolicyRef,
            String idempotencyPolicyRef, String transaction) {

        /** The read-write unit of work, a task's default. */
        public static final String TRANSACTION_REQUIRED = "required";

        /** A read-only unit of work. */
        public static final String TRANSACTION_READ_ONLY = "read-only";

        /** No unit of work: the task touches no data. */
        public static final String TRANSACTION_NONE = "none";

        /**
         * Creates the declaration; the transaction, the one field a manifest may leave out, defaults to
         * {@code required}.
         */
        public ProvidedTask {
            taskId = requireText(taskId, "taskId");
            handlerId = requireText(handlerId, "handlerId");
            scopePolicyRef = requireText(scopePolicyRef, "scopePolicyRef");
            executionIdentityPolicyRef = requireText(executionIdentityPolicyRef, "executionIdentityPolicyRef");
            triggerPolicyRef = requireText(triggerPolicyRef, "triggerPolicyRef");
            timeoutPolicyRef = requireText(timeoutPolicyRef, "timeoutPolicyRef");
            concurrencyPolicyRef = requireText(concurrencyPolicyRef, "concurrencyPolicyRef");
            retryPolicyRef = requireText(retryPolicyRef, "retryPolicyRef");
            idempotencyPolicyRef = requireText(idempotencyPolicyRef, "idempotencyPolicyRef");
            transaction = transaction == null ? TRANSACTION_REQUIRED : requireText(transaction, "transaction");
        }
    }

    /**
     * A command the plugin submits. It names no policies: the command is delivered under its provider's (root
     * BRX-RS-MANIFEST-025, MANIFEST-026; standard-link plan D102).
     *
     * @param commandType the command type
     * @param versionRange the versions it sends
     * @param required whether the plugin cannot run without a provider
     */
    public record ConsumedCommand(String commandType, String versionRange, boolean required) {

        /**
         * Creates the declaration.
         */
        public ConsumedCommand {
            commandType = requireText(commandType, "commandType");
            versionRange = requireText(versionRange, "versionRange");
        }
    }

    /**
     * A query the plugin provides (root BRX-RS-MANIFEST-025). Its version is the version both its schemas carry.
     *
     * @param queryType the query type, {@code <pluginId>.<name>}
     * @param requestSchemaRef the request schema
     * @param responseSchemaRef the response schema
     * @param handlerId its handler id
     * @param scopePolicyRef scope policy reference
     * @param accessPolicyRef access policy reference
     * @param timeoutPolicyRef timeout policy reference
     * @param concurrencyPolicyRef concurrency policy reference
     */
    public record ProvidedQuery(String queryType, String requestSchemaRef, String responseSchemaRef, String handlerId,
            String scopePolicyRef, String accessPolicyRef, String timeoutPolicyRef, String concurrencyPolicyRef) {

        /**
         * Creates the declaration.
         */
        public ProvidedQuery {
            queryType = requireText(queryType, "queryType");
            requestSchemaRef = requireText(requestSchemaRef, "request.schemaRef");
            responseSchemaRef = requireText(responseSchemaRef, "response.schemaRef");
            handlerId = requireText(handlerId, "handlerId");
            scopePolicyRef = requireText(scopePolicyRef, "scopePolicyRef");
            accessPolicyRef = requireText(accessPolicyRef, "accessPolicyRef");
            timeoutPolicyRef = requireText(timeoutPolicyRef, "timeoutPolicyRef");
            concurrencyPolicyRef = requireText(concurrencyPolicyRef, "concurrencyPolicyRef");
        }

        /**
         * Returns the contract version, the version of the request schema.
         *
         * @return {@code major.minor.patch}, or blank when the schema reference has none
         */
        public String version() {
            return versionOf(requestSchemaRef);
        }

        /**
         * Returns the contract's major version.
         *
         * @return the major version, or {@code -1} when the version is malformed
         */
        public int major() {
            String version = version();
            int dot = version.indexOf('.');
            try {
                return Integer.parseInt(dot < 0 ? version : version.substring(0, dot));
            } catch (NumberFormatException malformed) {
                return -1;
            }
        }

        /**
         * Returns the key a host knows the query by: its type and major version.
         *
         * @return {@code <queryType>#<major>}
         */
        public String key() {
            return keyOf(queryType, major());
        }

        /**
         * Returns the key of a query type and major version.
         *
         * @param queryType the query type
         * @param major the major version
         * @return {@code <queryType>#<major>}
         */
        public static String keyOf(String queryType, int major) {
            return queryType + "#" + major;
        }
    }

    /**
     * A query the plugin calls.
     *
     * @param queryType the query type
     * @param versionRange the versions it reads
     * @param required whether the plugin cannot be ready without the provider
     * @param timeoutPolicyRef timeout policy reference
     * @param retryPolicyRef retry policy reference
     */
    public record ConsumedQuery(String queryType, String versionRange, boolean required, String timeoutPolicyRef,
            String retryPolicyRef) {

        /**
         * Creates the declaration.
         */
        public ConsumedQuery {
            queryType = requireText(queryType, "queryType");
            versionRange = requireText(versionRange, "versionRange");
            timeoutPolicyRef = requireText(timeoutPolicyRef, "timeoutPolicyRef");
            retryPolicyRef = requireText(retryPolicyRef, "retryPolicyRef");
        }
    }

    /**
     * Manifest-declared plugin-owned internal contract.
     *
     * @param contractId stable internal contract id
     * @param contractType internal contract Java type
     * @param contractVersion semantic contract version
     * @param providerId stable provider id
     * @param owner owning plugin id
     * @param replayableWrites the write methods whose results the runtime may keep for an operational endpoint's replay
     */
    public record ProvidedInternalContract(
            String contractId,
            String contractType,
            String contractVersion,
            String providerId,
            String owner,
            Set<String> replayableWrites) {

        /**
         * Creates an internal contract declaration.
         */
        public ProvidedInternalContract {
            contractId = requireText(contractId, "contractId");
            contractType = requireText(contractType, "contractType");
            contractVersion = requireText(contractVersion, "contractVersion");
            providerId = requireText(providerId, "providerId");
            owner = requireText(owner, "owner");
            replayableWrites = replayableWrites == null ? Set.of() : Set.copyOf(replayableWrites);
        }
    }
}
