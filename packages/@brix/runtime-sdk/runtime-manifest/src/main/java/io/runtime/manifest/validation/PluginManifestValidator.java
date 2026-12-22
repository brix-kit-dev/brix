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
package io.runtime.manifest.validation;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.runtime.manifest.model.PluginManifest;
import io.runtime.manifest.version.BrixRange;
import io.runtime.manifest.version.SemVer;

/**
 * Validator for the v3.0.10 plugin manifest contract.
 *
 * <p>This validator intentionally checks invariant rules that are independent of
 * a particular Host or infrastructure implementation. The structure is the
 * {@link PluginManifestSchema}'s: the loader checks every manifest against it
 * first, and this class checks the rules a schema cannot express (patterns of
 * names, versions and ranges, uniqueness, what one declaration requires of
 * another).</p>
 *
 * @author Runtime SDK Team
 * @since 3.0.10
 */
public final class PluginManifestValidator {

    /**
     * Current plugin manifest API version.
     */
    public static final String API_VERSION = "brix.io/v1";

    /**
     * Required classpath resource path for active plugin manifests.
     */
    public static final String ACTIVE_MANIFEST_RESOURCE = "META-INF/brix/plugin-manifest.yaml";

    /** The statuses a successful endpoint can declare (standard-link plan L7.3). */
    private static final Set<Object> ENDPOINT_STATUSES = Set.of(200, 201, 202, 204);
    private static final Set<String> REPLAYED_METHODS = Set.of("POST", "PUT", "PATCH", "DELETE");

    /** The units of work a task can declare (root BRX-RS-DATA-028). */
    private static final Set<String> TASK_TRANSACTIONS = Set.of("required", "read-only", "none");

    private static final String PERSISTENCE = "io.runtime.sdk.capability.PersistenceCapability";

    private static final Pattern PLUGIN_ID_PATTERN = Pattern.compile("^[a-z][a-z0-9-]*$");
    /** A query's or a command's name: the provider's plugin id, a dot, and a name. */
    private static final Pattern CONTRACT_NAME_PATTERN =
        Pattern.compile("^[a-z][a-z0-9-]*(\\.[a-z][a-z0-9-]*)+$");
    private static final Pattern STORAGE_ID_PATTERN = Pattern.compile("^[a-z][a-z0-9_]{0,30}$");
    private static final Pattern SQL_NAME_PATTERN = Pattern.compile("^[a-z][a-z0-9_]{0,62}$");
    private static final Pattern ACTION_PATTERN = Pattern.compile("^[A-Z][A-Z0-9_]{0,63}$");
    /** A contract's schema: whose it is, which one, and its version, which is a release. */
    private static final Pattern SCHEMA_REF_PATTERN = Pattern.compile(
        "brix://schemas/[a-z][a-z0-9-]*/[a-z][a-z0-9-]*/([0-9.]+)");

    /**
     * Runtime custodians root blueprint appendix A registers ({@code manifest.custodialWrites.runtimeCustodians}).
     * Only these may appear in {@code data.custodialWrites[].custodian}.
     */
    public static final Set<String> RUNTIME_CUSTODIANS = Set.of("runtime.tenant-policy-audit",
        "runtime.message-operations");

    /**
     * Validates the manifest and returns all violations.
     *
     * @param manifest plugin manifest
     * @return validation result
     */
    public ValidationResult validate(PluginManifest manifest) {
        ValidationResult result = new ValidationResult();
        if (manifest == null) {
            result.addError("manifest", "Plugin manifest is required");
            return result;
        }

        requireEquals(result, "apiVersion", manifest.getApiVersion(), API_VERSION);
        requireEquals(result, "kind", manifest.getKind(), "Plugin");
        validateMetadata(manifest.getMetadata(), result);
        validateRuntime(manifest.getRuntime(), result);
        validateCapabilities("capabilities.required", capabilities(manifest, true), result);
        validateCapabilities("capabilities.optional", capabilities(manifest, false), result);
        validateQueries(manifest, result);
        validateCommands(manifest, result);
        validateTasks(manifest, result);
        validateEvents(manifest, result);
        validateInternalContracts(manifest.getInternalContracts(), result);
        validateReplayableWrites(manifest, result);
        validateRoutes(manifest, result);
        validateExternalServices(manifest, result);
        validateData(manifest.getData(), result);
        validateConfig(manifest.getConfig(), result);
        validateUi(manifest.getUi(), result);
        return result;
    }

    /**
     * Validates the manifest and throws on any error.
     *
     * @param manifest plugin manifest
     */
    public void validateOrThrow(PluginManifest manifest) {
        ValidationResult result = validate(manifest);
        if (!result.isValid()) {
            throw new ManifestValidationException(manifest == null ? null : manifest.pluginId(), result);
        }
    }

    private void validateMetadata(PluginManifest.Metadata metadata, ValidationResult result) {
        if (metadata == null) {
            result.addError("metadata", "metadata is required");
            return;
        }
        requirePattern(result, "metadata.pluginId", metadata.getPluginId(), PLUGIN_ID_PATTERN);
        requirePresent(result, "metadata.name", metadata.getName());
        requireVersion(result, "metadata.version", metadata.getVersion());
        requirePresent(result, "metadata.vendor", metadata.getVendor());
        requirePresent(result, "metadata.license", metadata.getLicense());
    }

    private void validateRuntime(PluginManifest.Runtime runtime, ValidationResult result) {
        if (runtime == null) {
            result.addError("runtime", "runtime is required");
            return;
        }
        Optional<SemVer> compiledAgainst =
            requireVersion(result, "runtime.compiledAgainst", runtime.getCompiledAgainst());
        Optional<BrixRange> supported = requireRange(result, "runtime.supportedRange", runtime.getSupportedRange());
        // Root BRX-RS-CAP-018.
        if (compiledAgainst.isPresent() && supported.isPresent() && !supported.get().contains(compiledAgainst.get())) {
            result.addError("runtime.supportedRange", supported.get() + " does not hold " + compiledAgainst.get()
                + ", the runtime version the plugin is compiled against");
        }
    }

    private boolean requires(PluginManifest manifest, String capability) {
        return capabilities(manifest, true).stream().anyMatch(ref -> ref != null && capability.equals(ref.getId()));
    }

    private List<PluginManifest.CapabilityRef> capabilities(PluginManifest manifest, boolean required) {
        if (manifest.getCapabilities() == null) {
            return List.of();
        }
        return required ? manifest.getCapabilities().getRequired() : manifest.getCapabilities().getOptional();
    }

    private void validateCapabilities(
            String field,
            List<PluginManifest.CapabilityRef> capabilities,
            ValidationResult result) {
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < capabilities.size(); i++) {
            PluginManifest.CapabilityRef ref = capabilities.get(i);
            String prefix = field + "[" + i + "]";
            if (ref == null) {
                result.addError(prefix, "Capability reference is required");
                continue;
            }
            requirePresent(result, prefix + ".id", ref.getId());
            requireRange(result, prefix + ".version", ref.getVersion());
            if (ref.getId() != null && !ids.add(ref.getId())) {
                result.addError(prefix + ".id", "Duplicate capability id: " + ref.getId());
            }
        }
    }

    /**
     * Queries are named by their type, which starts with the providing plugin's id (root BRX-RS-MANIFEST-025,
     * MANIFEST-026). The request and response schemas carry the same version, the version of the query's contract;
     * a plugin reads its own data through its own repositories, so it does not consume a query it provides; and a
     * consumer declares the capability it calls queries through.
     */
    private void validateQueries(PluginManifest manifest, ValidationResult result) {
        List<PluginManifest.ContractRef> provides = manifest.getQueries() != null
            ? manifest.getQueries().getProvides() : List.of();
        List<PluginManifest.ContractRef> consumes = manifest.getQueries() != null
            ? manifest.getQueries().getConsumes() : List.of();
        String pluginId = manifest.getMetadata() != null ? manifest.getMetadata().getPluginId() : null;
        Set<String> provided = new HashSet<>();
        Set<String> handlers = new HashSet<>();
        for (int i = 0; i < provides.size(); i++) {
            PluginManifest.ContractRef ref = provides.get(i);
            String prefix = "queries.provides[" + i + "]";
            if (ref == null) {
                result.addError(prefix, "Query provider is required");
                continue;
            }
            requirePattern(result, prefix + ".queryType", ref.getQueryType(), CONTRACT_NAME_PATTERN);
            if (pluginId != null && ref.getQueryType() != null && !ref.getQueryType().startsWith(pluginId + ".")) {
                result.addError(prefix + ".queryType", "A provided query is named <pluginId>.<name>: "
                    + ref.getQueryType());
            }
            requirePresent(result, prefix + ".handlerId", ref.getHandlerId());
            if (ref.getHandlerId() != null && !handlers.add(ref.getHandlerId())) {
                result.addError(prefix + ".handlerId", "Duplicate query handler id: " + ref.getHandlerId());
            }
            String request = schemaRefOf(ref.getRequest());
            String response = schemaRefOf(ref.getResponse());
            requireSchemaRef(result, prefix + ".request.schemaRef", request);
            requireSchemaRef(result, prefix + ".response.schemaRef", response);
            Optional<SemVer> requested = contractVersion(request);
            Optional<SemVer> answered = contractVersion(response);
            if (requested.isPresent() && answered.isPresent() && !requested.equals(answered)) {
                result.addError(prefix + ".response.schemaRef", "The request and response schemas of a query carry "
                    + "the version of its contract, so they must be the same: " + requested.get() + " and "
                    + answered.get());
            }
            if (ref.getQueryType() != null
                    && !provided.add(ref.getQueryType() + "#" + requested.map(SemVer::major).orElse(null))) {
                result.addError(prefix + ".queryType", "Duplicate provided query type: " + ref.getQueryType());
            }
        }
        Set<String> consumed = new HashSet<>();
        for (int i = 0; i < consumes.size(); i++) {
            PluginManifest.ContractRef ref = consumes.get(i);
            String prefix = "queries.consumes[" + i + "]";
            if (ref == null) {
                result.addError(prefix, "Query consumer is required");
                continue;
            }
            requirePattern(result, prefix + ".queryType", ref.getQueryType(), CONTRACT_NAME_PATTERN);
            if (ref.getQueryType() != null && !consumed.add(ref.getQueryType())) {
                result.addError(prefix + ".queryType", "Duplicate consumed query type: " + ref.getQueryType());
            }
            if (pluginId != null && ref.getQueryType() != null && ref.getQueryType().startsWith(pluginId + ".")) {
                result.addError(prefix + ".queryType", "A plugin reads its own data through its own repositories, "
                    + "not through its own query: " + ref.getQueryType());
            }
            if (ref.getVersionRange() != null && !ref.getVersionRange().isBlank()) {
                requireRange(result, prefix + ".versionRange", ref.getVersionRange());
            } else {
                result.addError(prefix + ".versionRange", "A consumed query names the versions it reads");
            }
            if (ref.getRequired() == null) {
                result.addError(prefix + ".required", "A consumed query says whether the plugin requires it");
            }
        }
        if (!consumes.isEmpty() && !declares(manifest, "io.runtime.sdk.capability.QueryCapability")) {
            result.addError("capabilities", "Query consumers must declare io.runtime.sdk.capability.QueryCapability");
        }
    }

    private void requireSchemaRef(ValidationResult result, String field, String schemaRef) {
        if (contractVersion(schemaRef).isEmpty()) {
            result.addError(field, "Expected brix://schemas/<plugin>/<name>/<major.minor.patch>");
        }
    }

    /** The version a complete reference to a contract's schema ends in. */
    private static Optional<SemVer> contractVersion(String schemaRef) {
        Matcher reference = SCHEMA_REF_PATTERN.matcher(schemaRef == null ? "" : schemaRef);
        return reference.matches() && SemVer.isVersion(reference.group(1))
            ? Optional.of(SemVer.parse(reference.group(1))) : Optional.empty();
    }

    private static String schemaRefOf(Map<String, Object> schema) {
        Object ref = schema == null ? null : schema.get("schemaRef");
        return ref instanceof String text ? text : null;
    }

    private boolean declares(PluginManifest manifest, String capability) {
        return java.util.stream.Stream.concat(capabilities(manifest, true).stream(), capabilities(manifest, false).stream())
            .anyMatch(ref -> ref != null && capability.equals(ref.getId()));
    }

    /**
     * Commands are named by their type (root BRX-RS-MESSAGE-010), which starts with the provider's plugin id as a
     * query's does. A provider handles them in its own transaction, so it keeps an inbox and requires persistence
     * (MESSAGE-014); a consumer writes them to its own outbox (MESSAGE-011).
     */
    private void validateCommands(PluginManifest manifest, ValidationResult result) {
        List<PluginManifest.ContractRef> provides = manifest.getCommands() != null
            ? manifest.getCommands().getProvides() : List.of();
        List<PluginManifest.ContractRef> consumes = manifest.getCommands() != null
            ? manifest.getCommands().getConsumes() : List.of();
        String pluginId = manifest.getMetadata() != null ? manifest.getMetadata().getPluginId() : null;
        Set<String> provided = new HashSet<>();
        Set<String> handlers = new HashSet<>();
        for (int i = 0; i < provides.size(); i++) {
            PluginManifest.ContractRef ref = provides.get(i);
            String prefix = "commands.provides[" + i + "]";
            if (ref == null) {
                result.addError(prefix, "Command provider is required");
                continue;
            }
            requirePattern(result, prefix + ".commandType", ref.getCommandType(), CONTRACT_NAME_PATTERN);
            if (pluginId != null && ref.getCommandType() != null && !ref.getCommandType().startsWith(pluginId + ".")) {
                result.addError(prefix + ".commandType", "A provided command is named <pluginId>.<name>: "
                    + ref.getCommandType());
            }
            requirePresent(result, prefix + ".handlerId", ref.getHandlerId());
            if (ref.getCommandType() != null && !provided.add(ref.getCommandType())) {
                result.addError(prefix + ".commandType", "Duplicate provided command type: " + ref.getCommandType());
            }
            if (ref.getHandlerId() != null && !handlers.add(ref.getHandlerId())) {
                result.addError(prefix + ".handlerId", "Duplicate command handler id: " + ref.getHandlerId());
            }
            requireSchemaRef(result, prefix + ".request.schemaRef", schemaRefOf(ref.getRequest()));
            // Root BRX-RS-MANIFEST-025: a provided command names one policy of each kind; the runtime resolves them.
            requirePresent(result, prefix + ".scopePolicyRef", ref.getScopePolicyRef());
            requirePresent(result, prefix + ".accessPolicyRef", ref.getAccessPolicyRef());
            requirePresent(result, prefix + ".timeoutPolicyRef", ref.getTimeoutPolicyRef());
            requirePresent(result, prefix + ".concurrencyPolicyRef", ref.getConcurrencyPolicyRef());
            requirePresent(result, prefix + ".retryPolicyRef", ref.getRetryPolicyRef());
            requirePresent(result, prefix + ".idempotencyPolicyRef", ref.getIdempotencyPolicyRef());
        }
        Set<String> consumed = new HashSet<>();
        for (int i = 0; i < consumes.size(); i++) {
            PluginManifest.ContractRef ref = consumes.get(i);
            String prefix = "commands.consumes[" + i + "]";
            if (ref == null) {
                result.addError(prefix, "Command consumer is required");
                continue;
            }
            requirePattern(result, prefix + ".commandType", ref.getCommandType(), CONTRACT_NAME_PATTERN);
            if (ref.getCommandType() != null && !consumed.add(ref.getCommandType())) {
                result.addError(prefix + ".commandType", "Duplicate consumed command type: " + ref.getCommandType());
            }
            if (ref.getVersionRange() != null && !ref.getVersionRange().isBlank()) {
                requireRange(result, prefix + ".versionRange", ref.getVersionRange());
            } else {
                result.addError(prefix + ".versionRange", "A consumed command names the versions it sends");
            }
            if (ref.getRequired() == null) {
                result.addError(prefix + ".required", "A consumed command says whether the plugin requires it");
            }
            // Root BRX-RS-MANIFEST-025, MANIFEST-026 (standard-link plan D102): a command is delivered under its
            // provider's policies, so a policy its sender wrote would be a placeholder that takes no effect.
            refuseSenderPolicy(result, prefix + ".timeoutPolicyRef", "timeout", ref.getTimeoutPolicyRef());
            refuseSenderPolicy(result, prefix + ".retryPolicyRef", "retry", ref.getRetryPolicyRef());
            refuseSenderPolicy(result, prefix + ".idempotencyPolicyRef", "idempotency", ref.getIdempotencyPolicyRef());
        }
        if (!consumes.isEmpty() && !declares(manifest, "io.runtime.sdk.capability.CommandCapability")) {
            result.addError("capabilities", "Command consumers must declare io.runtime.sdk.capability.CommandCapability");
        }
        List<PluginManifest.EventSubscribe> subscribes = manifest.getEvents() != null
            ? manifest.getEvents().getSubscribes() : List.of();
        for (PluginManifest.EventSubscribe subscribe : subscribes) {
            if (subscribe != null && subscribe.getHandlerId() != null && handlers.contains(subscribe.getHandlerId())) {
                // The inbox records each delivery by handler id: one id serves one subscription or one command.
                result.addError("commands.provides", "Handler id " + subscribe.getHandlerId()
                    + " serves both an event subscription and a command");
            }
        }
        PluginManifest.DataSection data = manifest.getData();
        if (!provides.isEmpty()) {
            if (data == null || !hasText(data.getInbox())) {
                result.addError("data.inbox", "Command providers must declare data.inbox");
            }
            if (!requires(manifest, PERSISTENCE)) {
                result.addError("capabilities.required", "Command providers must require " + PERSISTENCE);
            }
        }
        if (!consumes.isEmpty() && (data == null || !hasText(data.getOutbox()))) {
            result.addError("data.outbox", "Command consumers must declare data.outbox");
        }
    }

    /**
     * Tasks come only from the manifest (root BRX-RS-MANIFEST-025, MANIFEST-026): each names one policy of each kind,
     * which the runtime resolves at startup, and a handler of its own. A task runs in the plugin's read-write unit of
     * work unless it declares {@code transaction: read-only} or {@code none} (root BRX-RS-DATA-028), so the plugin
     * then requires its persistence.
     */
    private void validateTasks(PluginManifest manifest, ValidationResult result) {
        List<PluginManifest.Task> tasks = manifest.getTasks() != null ? manifest.getTasks().getProvides() : List.of();
        Set<String> ids = new HashSet<>();
        Set<String> handlers = new HashSet<>();
        boolean inUnitOfWork = false;
        for (int i = 0; i < tasks.size(); i++) {
            PluginManifest.Task task = tasks.get(i);
            String prefix = "tasks.provides[" + i + "]";
            if (task == null) {
                result.addError(prefix, "Task is required");
                continue;
            }
            requirePresent(result, prefix + ".taskId", task.getTaskId());
            requirePresent(result, prefix + ".handlerId", task.getHandlerId());
            requirePresent(result, prefix + ".scopePolicyRef", task.getScopePolicyRef());
            requirePresent(result, prefix + ".executionIdentityPolicyRef", task.getExecutionIdentityPolicyRef());
            requirePresent(result, prefix + ".triggerPolicyRef", task.getTriggerPolicyRef());
            requirePresent(result, prefix + ".timeoutPolicyRef", task.getTimeoutPolicyRef());
            requirePresent(result, prefix + ".concurrencyPolicyRef", task.getConcurrencyPolicyRef());
            requirePresent(result, prefix + ".retryPolicyRef", task.getRetryPolicyRef());
            requirePresent(result, prefix + ".idempotencyPolicyRef", task.getIdempotencyPolicyRef());
            if (task.getTaskId() != null && !ids.add(task.getTaskId())) {
                result.addError(prefix + ".taskId", "Duplicate task id: " + task.getTaskId());
            }
            if (task.getHandlerId() != null && !handlers.add(task.getHandlerId())) {
                result.addError(prefix + ".handlerId", "Duplicate task handler id: " + task.getHandlerId());
            }
            String transaction = task.getTransaction();
            if (transaction != null && !TASK_TRANSACTIONS.contains(transaction)) {
                result.addError(prefix + ".transaction", "A task's transaction is required, read-only or none");
            }
            inUnitOfWork |= !"none".equals(transaction);
        }
        if (inUnitOfWork && !requires(manifest, PERSISTENCE)) {
            result.addError("capabilities.required", "A task runs in the plugin's unit of work and needs "
                + PERSISTENCE + "; a task that touches no data declares transaction: none");
        }
    }

    private void validateEvents(PluginManifest manifest, ValidationResult result) {
        List<PluginManifest.EventPublish> publishes = manifest.getEvents() != null
            ? manifest.getEvents().getPublishes() : List.of();
        List<PluginManifest.EventSubscribe> subscribes = manifest.getEvents() != null
            ? manifest.getEvents().getSubscribes() : List.of();

        boolean persistentPublisher = false;
        Set<String> publishIds = new HashSet<>();
        for (int i = 0; i < publishes.size(); i++) {
            PluginManifest.EventPublish publish = publishes.get(i);
            String prefix = "events.publishes[" + i + "]";
            if (publish == null) {
                result.addError(prefix, "Event publish declaration is required");
                continue;
            }
            requirePresent(result, prefix + ".eventType", publish.getEventType());
            requireSchemaRef(result, prefix + ".schemaRef", publish.getSchemaRef());
            requireVersion(result, prefix + ".version", publish.getVersion());
            if (hasText(publish.getVersion()) && contractVersion(publish.getSchemaRef()).isPresent()
                    && !publish.getSchemaRef().endsWith("/" + publish.getVersion())) {
                result.addError(prefix + ".version", "An event has the version of its schema, "
                    + publish.getSchemaRef() + ", not " + publish.getVersion());
            }
            requireReliability(result, prefix + ".reliability", publish.getReliability());
            if (isPersistentReliability(publish.getReliability())) {
                persistentPublisher = true;
            }
            if (publish.getEventType() != null && !publishIds.add(publish.getEventType())) {
                result.addError(prefix + ".eventType", "Duplicate published event type: " + publish.getEventType());
            }
        }

        if (persistentPublisher && !hasText(manifest.getData() != null ? manifest.getData().getOutbox() : null)) {
            result.addError("data.outbox", "CRITICAL/STANDARD event publishers must declare data.outbox");
        }
        if (persistentPublisher && !hasText(manifest.getData() != null ? manifest.getData().getStorageId() : null)) {
            result.addError("data.storageId", "CRITICAL/STANDARD event publishers must declare data.storageId");
        }

        Set<String> subscriptionIds = new HashSet<>();
        Set<String> handlerIds = new HashSet<>();
        for (int i = 0; i < subscribes.size(); i++) {
            PluginManifest.EventSubscribe subscribe = subscribes.get(i);
            String prefix = "events.subscribes[" + i + "]";
            if (subscribe == null) {
                result.addError(prefix, "Event subscription declaration is required");
                continue;
            }
            requirePresent(result, prefix + ".subscriptionId", subscribe.getSubscriptionId());
            requirePresent(result, prefix + ".eventType", subscribe.getEventType());
            requireRange(result, prefix + ".schemaRange", subscribe.getSchemaRange());
            requirePresent(result, prefix + ".handlerId", subscribe.getHandlerId());
            requirePresent(result, prefix + ".retryPolicyRef", subscribe.getRetryPolicyRef());
            requirePresent(result, prefix + ".idempotencyPolicyRef", subscribe.getIdempotencyPolicyRef());
            if (subscribe.getSubscriptionId() != null && !subscriptionIds.add(subscribe.getSubscriptionId())) {
                result.addError(prefix + ".subscriptionId",
                    "Duplicate subscription id: " + subscribe.getSubscriptionId());
            }
            if (subscribe.getHandlerId() != null && !handlerIds.add(subscribe.getHandlerId())) {
                result.addError(prefix + ".handlerId", "Duplicate event handler id: " + subscribe.getHandlerId());
            }
        }

        // Root BRX-RS-MANIFEST-025: a subscription with no-durable-idempotency keeps no inbox.
        boolean keepsInbox = subscribes.stream()
            .anyMatch(subscribe -> !"no-durable-idempotency".equals(subscribe.getIdempotencyPolicyRef()));
        if (keepsInbox && !hasText(manifest.getData() != null ? manifest.getData().getInbox() : null)) {
            result.addError("data.inbox", "Event subscribers that keep a persistent inbox must declare data.inbox");
        }
        // Root BRX-RS-MESSAGE-025: the inbox record and the handler's effects share the Owner's transaction.
        if (keepsInbox && !requires(manifest, PERSISTENCE)) {
            result.addError("capabilities.required",
                "Event subscribers that keep a persistent inbox must require " + PERSISTENCE);
        }
        if (!subscribes.isEmpty() && !hasText(manifest.getData() != null ? manifest.getData().getStorageId() : null)) {
            result.addError("data.storageId", "Event subscribers must declare data.storageId");
        }
    }

    private void validateRoutes(PluginManifest manifest, ValidationResult result) {
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < manifest.endpointDeclarations().size(); i++) {
            PluginManifest.Route route = manifest.endpointDeclarations().get(i);
            String prefix = manifest.getEndpoints() != null && !manifest.getEndpoints().getProvides().isEmpty()
                ? "endpoints.provides[" + i + "]"
                : "routes[" + i + "]";
            if (route == null) {
                result.addError(prefix, "Endpoint declaration is required");
                continue;
            }
            requirePresent(result, prefix + ".endpointId", route.getEndpointId());
            requirePresent(result, prefix + ".path", route.getPath());
            requirePresent(result, prefix + ".method", route.getMethod());
            if (route.getEndpointId() != null && !ids.add(route.getEndpointId())) {
                result.addError(prefix + ".endpointId", "Duplicate endpoint id: " + route.getEndpointId());
            }
            // Standard-link plan L7.3: the status a success answers with, 200 unless the endpoint names another.
            Object status = route.getResponse() == null ? null : route.getResponse().get("status");
            if (status != null && !ENDPOINT_STATUSES.contains(status)) {
                result.addError(prefix + ".response.status", "A successful endpoint answers 200, 201, 202 or 204");
            }
            // Root BRX-RS-MANIFEST-018: the runtime replays the results of a required endpoint (standard-link plan
            // point 10a); it does not provide optional (idempotency design D72).
            Map<String, Object> idempotency = route.getIdempotency() == null ? Map.of() : route.getIdempotency();
            if ("optional".equals(idempotency.get("mode"))) {
                result.addError(prefix + ".idempotency.mode", "Endpoint idempotency optional is not provided; declare "
                    + "required, or not-applicable and keep the handler idempotent by its business key");
            }
            // The endpoint says how long its results are kept, and only an endpoint with results says it (root
            // BRX-RS-MANIFEST-017; standard-link plan D300).
            String retention = prefix + ".idempotency.retentionPolicyRef";
            if (route.replaysResults()) {
                requirePresent(result, retention,
                    idempotency.get("retentionPolicyRef") instanceof String policyRef ? policyRef : null);
                validateReplay(manifest, route, prefix + ".idempotency.mode", result);
            } else if (idempotency.containsKey("retentionPolicyRef")) {
                result.addError(retention, "Only results the runtime replays are kept: declare idempotency.mode "
                    + "required, or no retentionPolicyRef");
            }
        }
    }

    /** Idempotency design D74: what the runtime needs to replay an endpoint's results. */
    private void validateReplay(PluginManifest manifest, PluginManifest.Route route, String path,
            ValidationResult result) {
        String method = route.getMethod() == null ? "" : route.getMethod().toUpperCase(Locale.ROOT);
        if (!REPLAYED_METHODS.contains(method)) {
            result.addError(path, "Only POST, PUT, PATCH and DELETE endpoints have results to replay");
        }
        // A 204 names its response schema too, an empty one, as the manifest schema requires of every endpoint (root
        // BRX-RS-MANIFEST-017, 018; standard-link plan D153): the runtime replays only its status.
        if (!hasSchemaRef(route.getRequest()) || !hasSchemaRef(route.getResponse())) {
            result.addError(path, "An endpoint whose results are replayed declares its request and response schemas");
        }
        Object authentication = route.getAuthentication() == null ? null : route.getAuthentication().get("mode");
        if (!"required".equals(authentication)) {
            result.addError(path, "An endpoint whose results are replayed needs authentication.mode required: its "
                + "keys belong to the caller");
        }
        if (manifest.getData() == null || !hasText(manifest.getData().getStorageId())) {
            result.addError("data.storageId", "Endpoints whose results are replayed need data.storageId");
        }
        if (!requires(manifest, PERSISTENCE)) {
            result.addError("capabilities.required",
                "Endpoints whose results are replayed must require " + PERSISTENCE);
        }
    }

    private boolean hasSchemaRef(Map<String, Object> contract) {
        return contract != null && contract.get("schemaRef") instanceof String schemaRef && hasText(schemaRef);
    }

    /** Root BRX-RS-ERROR-014; standard-link plan L8.2: each service names its directory entry and its policies. */
    private void validateExternalServices(PluginManifest manifest, ValidationResult result) {
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < manifest.getExternalServices().size(); i++) {
            PluginManifest.ExternalService service = manifest.getExternalServices().get(i);
            String prefix = "externalServices[" + i + "]";
            if (service == null) {
                result.addError(prefix, "External service declaration is required");
                continue;
            }
            if (service.getId() == null || !PLUGIN_ID_PATTERN.matcher(service.getId()).matches()) {
                result.addError(prefix + ".id", "External service id must be lower-case letters, digits and -");
            } else if (!ids.add(service.getId())) {
                result.addError(prefix + ".id", "Duplicate external service id: " + service.getId());
            }
            if (service.getBaseUrlRef() == null || !PLUGIN_ID_PATTERN.matcher(service.getBaseUrlRef()).matches()) {
                result.addError(prefix + ".baseUrlRef",
                    "baseUrlRef must name the host's directory entry in lower-case letters, digits and -");
            }
            requirePresent(result, prefix + ".timeoutPolicyRef", service.getTimeoutPolicyRef());
            requirePresent(result, prefix + ".retryPolicyRef", service.getRetryPolicyRef());
            requirePresent(result, prefix + ".concurrencyPolicyRef", service.getConcurrencyPolicyRef());
        }
    }

    private void validateData(PluginManifest.DataSection data, ValidationResult result) {
        if (data == null) {
            return;
        }
        if (data.getStorageId() != null && !STORAGE_ID_PATTERN.matcher(data.getStorageId()).matches()) {
            result.addError("data.storageId", "storageId must match [a-z][a-z0-9_]{0,30}");
        }
        // Root BRX-RS-MESSAGE-023: the canonical messaging tables are named after the storage id.
        if (hasText(data.getStorageId())) {
            if (hasText(data.getOutbox()) && !data.getOutbox().equals(data.getStorageId() + "_outbox")) {
                result.addError("data.outbox", "the outbox must be named " + data.getStorageId() + "_outbox");
            }
            if (hasText(data.getInbox()) && !data.getInbox().equals(data.getStorageId() + "_inbox")) {
                result.addError("data.inbox", "the inbox must be named " + data.getStorageId() + "_inbox");
            }
        }
        validateCustodialWrites(data, result);
    }

    /** Root BRX-RS-MANIFEST-031. Whether the table is the owner's is checked where the owner's mapping is known. */
    private void validateCustodialWrites(PluginManifest.DataSection data, ValidationResult result) {
        List<PluginManifest.CustodialWrite> writes = data.getCustodialWrites();
        if (!writes.isEmpty() && !hasText(data.getStorageId())) {
            result.addError("data.custodialWrites", "Custodial writes need data.storageId: only a Data Owner registers them");
        }
        Set<String> registered = new HashSet<>();
        for (int i = 0; i < writes.size(); i++) {
            PluginManifest.CustodialWrite write = writes.get(i);
            String field = "data.custodialWrites[" + i + "]";
            requirePattern(result, field + ".table", write.getTable(), SQL_NAME_PATTERN);
            if (write.getCustodian() == null || !RUNTIME_CUSTODIANS.contains(write.getCustodian())) {
                result.addError(field + ".custodian", "custodian must be one of " + RUNTIME_CUSTODIANS);
            }
            if (!List.of("INSERT").equals(write.getOperations())) {
                result.addError(field + ".operations", "operations must be [INSERT]");
            }
            if (write.getColumns().isEmpty()
                    || new HashSet<>(write.getColumns()).size() != write.getColumns().size()
                    || !write.getColumns().stream().allMatch(column -> column != null && SQL_NAME_PATTERN.matcher(column).matches())) {
                result.addError(field + ".columns", "columns must list distinct column names");
            }
            if (!write.getActions().stream().allMatch(action -> action != null && ACTION_PATTERN.matcher(action).matches())) {
                result.addError(field + ".actions", "actions must be action ids");
            }
            requireSchemaRef(result, field + ".recordSchemaRef", write.getRecordSchemaRef());
            if (!registered.add(write.getTable() + "|" + write.getCustodian())) {
                result.addError(field, "table and custodian are registered more than once");
            }
        }
    }

    private void validateConfig(List<PluginManifest.ConfigEntry> config, ValidationResult result) {
        Set<String> keys = new HashSet<>();
        for (int i = 0; i < config.size(); i++) {
            PluginManifest.ConfigEntry entry = config.get(i);
            String prefix = "config[" + i + "]";
            if (entry == null) {
                result.addError(prefix, "Config entry is required");
                continue;
            }
            requirePresent(result, prefix + ".key", entry.getKey());
            requirePresent(result, prefix + ".type", entry.getType());
            if (entry.getKey() != null && !keys.add(entry.getKey())) {
                result.addError(prefix + ".key", "Duplicate config key: " + entry.getKey());
            }
            if (isSecret(entry.getSensitivity()) && entry.getDefaultValue() != null) {
                result.addError(prefix + ".defaultValue", "Secret config entries must not declare defaults");
            }
        }
    }

    private void validateUi(PluginManifest.UiSection ui, ValidationResult result) {
        if (ui != null) {
            validateUiPlatform("ui.web", ui.getWeb(), result);
            validateUiPlatform("ui.mobile", ui.getMobile(), result);
        }
    }

    private void validateUiPlatform(String field, PluginManifest.UiPlatform platform, ValidationResult result) {
        if (platform != null && platform.getRuntimeRange() != null) {
            requireRange(result, field + ".runtimeRange", platform.getRuntimeRange());
        }
    }

    /** Idempotency design D79: the owner keeps the results of its replayable writes in its own table. */
    private void validateReplayableWrites(PluginManifest manifest, ValidationResult result) {
        if (manifest.getInternalContracts() == null || manifest.getInternalContracts().getProvides().stream()
                .noneMatch(contract -> contract != null && !contract.getReplayableWrites().isEmpty())) {
            return;
        }
        if (manifest.getData() == null || !hasText(manifest.getData().getStorageId())) {
            result.addError("data.storageId", "An owner of replayable writes needs data.storageId");
        }
        if (!requires(manifest, PERSISTENCE)) {
            result.addError("capabilities.required", "An owner of replayable writes must require " + PERSISTENCE);
        }
    }

    private void validateInternalContracts(
            PluginManifest.InternalContractSection contracts,
            ValidationResult result) {
        if (contracts == null) {
            return;
        }
        Set<String> providedIds = new HashSet<>();
        for (int i = 0; i < contracts.getProvides().size(); i++) {
            PluginManifest.ProvidedInternalContract provided = contracts.getProvides().get(i);
            String prefix = "internalContracts.provides[" + i + "]";
            if (provided == null) {
                result.addError(prefix, "Provided internal contract is required");
                continue;
            }
            requirePresent(result, prefix + ".contractId", provided.getContractId());
            requirePresent(result, prefix + ".contractType", provided.getContractType());
            requireVersion(result, prefix + ".contractVersion", provided.getContractVersion());
            requirePresent(result, prefix + ".providerId", provided.getProviderId());
            requirePresent(result, prefix + ".owner", provided.getOwner());
            if (provided.getContractId() != null && !providedIds.add(provided.getContractId())) {
                result.addError(prefix + ".contractId", "Duplicate internal contract id: "
                    + provided.getContractId());
            }
        }
        Set<String> requiredIds = new HashSet<>();
        for (int i = 0; i < contracts.getRequires().size(); i++) {
            PluginManifest.RequiredInternalContract required = contracts.getRequires().get(i);
            String prefix = "internalContracts.requires[" + i + "]";
            if (required == null) {
                result.addError(prefix, "Required internal contract is required");
                continue;
            }
            requirePresent(result, prefix + ".contractId", required.getContractId());
            requirePresent(result, prefix + ".contractType", required.getContractType());
            requireRange(result, prefix + ".versionRange", required.getVersionRange());
            if (required.getRequired() == null) {
                result.addError(prefix + ".required", "Value is required");
            }
            requirePresent(result, prefix + ".privilegeAllowlistRef", required.getPrivilegeAllowlistRef());
            if (required.getContractId() != null && !requiredIds.add(required.getContractId())) {
                result.addError(prefix + ".contractId", "Duplicate internal contract id: "
                    + required.getContractId());
            }
        }
    }

    private void requireEquals(ValidationResult result, String field, String actual, String expected) {
        if (!expected.equals(actual)) {
            result.addError(field, "Expected " + expected);
        }
    }

    private void requirePresent(ValidationResult result, String field, String value) {
        if (value == null || value.isBlank()) {
            result.addError(field, "Value is required");
        }
    }

    private static void refuseSenderPolicy(ValidationResult result, String field, String kind, String value) {
        if (value != null) {
            result.addError(field, "A command sender declares no " + kind
                + " policy: the command is delivered under the policies of the plugin that provides it");
        }
    }

    private void requirePattern(ValidationResult result, String field, String value, Pattern pattern) {
        requirePresent(result, field, value);
        if (value != null && !value.isBlank() && !pattern.matcher(value).matches()) {
            result.addError(field, "Invalid value: " + value);
        }
    }

    private void requireReliability(ValidationResult result, String field, String value) {
        requirePresent(result, field, value);
        if (value == null || value.isBlank()) {
            return;
        }
        if (!"CRITICAL".equals(value) && !"STANDARD".equals(value) && !"BEST_EFFORT".equals(value)) {
            result.addError(field, "Expected one of CRITICAL, STANDARD, BEST_EFFORT");
        }
    }

    private static Optional<SemVer> requireVersion(ValidationResult result, String field, String value) {
        return read(result, field, value, SemVer::parse);
    }

    /** Every range is a Brix Range v1 that some version fits (root BRX-RS-CAP-007 to CAP-009). */
    private static Optional<BrixRange> requireRange(ValidationResult result, String field, String value) {
        return read(result, field, value, BrixRange::parse);
    }

    private static <T> Optional<T> read(
            ValidationResult result, String field, String value, Function<String, T> parser) {
        if (value == null || value.isBlank()) {
            result.addError(field, "Value is required");
            return Optional.empty();
        }
        try {
            return Optional.of(parser.apply(value));
        } catch (IllegalArgumentException unreadable) {
            result.addError(field, unreadable.getMessage());
            return Optional.empty();
        }
    }

    private boolean isSecret(String sensitivity) {
        return sensitivity != null && sensitivity.equalsIgnoreCase("secret");
    }

    private boolean isPersistentReliability(String reliability) {
        return "CRITICAL".equals(reliability) || "STANDARD".equals(reliability);
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
