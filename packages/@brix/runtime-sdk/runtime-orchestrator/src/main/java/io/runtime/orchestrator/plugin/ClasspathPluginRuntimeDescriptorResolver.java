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

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import io.runtime.manifest.loader.PluginManifestLoader;
import io.runtime.manifest.model.PluginManifest;
import io.runtime.manifest.validation.PluginManifestValidator;
import io.runtime.manifest.version.BrixRange;
import io.runtime.orchestrator.endpoint.EndpointAccessPolicy;
import io.runtime.orchestrator.endpoint.EndpointContract;
import io.runtime.orchestrator.endpoint.EndpointPolicies;
import io.runtime.orchestrator.endpoint.TenantGrantTable;
import io.runtime.orchestrator.external.ExternalServiceDeclaration;
import io.runtime.orchestrator.persistence.TenantAccessPolicy;
import io.runtime.sdk.event.EventReliability;
import io.runtime.sdk.plugin.BrixPlugin;

/**
 * Resolves runtime descriptors from classpath plugin manifests.
 *
 * <p>The one file that declares a plugin is {@value PluginManifestValidator#ACTIVE_MANIFEST_RESOURCE} in the artifact
 * that publishes its provider (root BRX-RS-MANIFEST-001, MANIFEST-003), checked against the manifest's JSON Schema when
 * it is read. {@link ServiceLoaderPluginDiscovery} refuses a manifest at any other place, and one without its plugin.</p>
 *
 * @author Runtime SDK Team
 * @since 3.0.10
 */
public final class ClasspathPluginRuntimeDescriptorResolver
        implements PluginRuntimeManager.PluginRuntimeDescriptorResolver {

    private final ClassLoader classLoader;
    private final PluginManifestLoader pluginManifestLoader;

    /**
     * Creates a resolver using the current thread context class loader.
     */
    public ClasspathPluginRuntimeDescriptorResolver() {
        this(Thread.currentThread().getContextClassLoader());
    }

    /**
     * Creates a resolver using an explicit class loader.
     *
     * @param classLoader class loader used to locate classpath manifests
     */
    public ClasspathPluginRuntimeDescriptorResolver(ClassLoader classLoader) {
        this.classLoader = classLoader != null ? classLoader : BrixPlugin.class.getClassLoader();
        this.pluginManifestLoader = new PluginManifestLoader();
    }

    /**
     * Resolves the descriptor for a discovered provider.
     *
     * @param plugin discovered plugin provider
     * @return descriptor when a same-artifact manifest exists
     */
    @Override
    public Optional<PluginRuntimeDescriptor> resolve(BrixPlugin plugin) {
        List<URL> manifests = sameArtifactManifests(plugin);
        if (manifests.size() > 1) {
            throw new PluginRuntimeException("Plugin provider " + plugin.getClass().getName()
                + " has multiple " + PluginManifestValidator.ACTIVE_MANIFEST_RESOURCE + " resources");
        }
        return manifests.stream().findFirst().map(this::loadActiveDescriptor);
    }

    private List<URL> sameArtifactManifests(BrixPlugin plugin) {
        try {
            return Collections.list(classLoader.getResources(PluginManifestValidator.ACTIVE_MANIFEST_RESOURCE)).stream()
                .filter(manifest -> isManifestOf(manifest, plugin))
                .toList();
        } catch (IOException e) {
            throw new PluginRuntimeException("Failed to scan classpath for "
                + PluginManifestValidator.ACTIVE_MANIFEST_RESOURCE, e);
        }
    }

    /**
     * Returns whether a manifest is in the artifact that publishes a plugin (root BRX-RS-MANIFEST-012).
     *
     * @param manifest where the manifest is on the class path
     * @param plugin discovered plugin provider
     * @return true when the manifest is this plugin's
     */
    static boolean isManifestOf(URL manifest, BrixPlugin plugin) {
        return belongsToCodeSource(manifest, codeSource(plugin));
    }

    private static URL codeSource(BrixPlugin plugin) {
        CodeSource source = plugin.getClass().getProtectionDomain().getCodeSource();
        if (source == null || source.getLocation() == null) {
            throw new PluginRuntimeException("Plugin provider " + plugin.getClass().getName()
                + " has no code source; cannot associate it with a manifest");
        }
        return source.getLocation();
    }

    private static boolean belongsToCodeSource(URL manifestUrl, URL codeSource) {
        String manifest = manifestUrl.toExternalForm();
        String source = codeSource.toExternalForm();
        if (manifest.startsWith("jar:")) {
            if (source.startsWith("jar:")) {
                return manifest.startsWith(jarCodeSourcePrefix(source));
            }
            return manifest.startsWith("jar:" + source + "!");
        }
        if (!"file".equals(manifestUrl.getProtocol()) || !"file".equals(codeSource.getProtocol())) {
            return false;
        }
        try {
            URI manifestUri = manifestUrl.toURI();
            URI sourceUri = codeSource.toURI();
            return manifestUri.getPath() != null
                && sourceUri.getPath() != null
                && manifestUri.getPath().startsWith(sourceUri.getPath());
        } catch (URISyntaxException e) {
            return false;
        }
    }

    private static String jarCodeSourcePrefix(String source) {
        if (source.endsWith("!/")) {
            return source;
        }
        if (source.endsWith("!")) {
            return source + "/";
        }
        return source + "!/";
    }

    private PluginRuntimeDescriptor loadActiveDescriptor(URL manifestUrl) {
        try (InputStream inputStream = manifestUrl.openStream()) {
            PluginManifest manifest = pluginManifestLoader.load(inputStream);
            // The manifest has passed its JSON Schema: each section and field read here without a check is required there.
            PluginRuntimeDescriptor.Builder builder =
                PluginRuntimeDescriptor.builder(manifest.pluginId(), manifest.version(),
                        BrixRange.parse(manifest.getRuntime().getSupportedRange()))
                    .requiredCapabilities(capabilityIds(manifest.getCapabilities().getRequired()))
                    .optionalCapabilities(capabilityIds(manifest.getCapabilities().getOptional()));
            for (PluginManifest.ContractRef provided : manifest.getQueries().getProvides()) {
                builder.providedQuery(new PluginRuntimeDescriptor.ProvidedQuery(provided.getQueryType(),
                    schemaRef(provided.getRequest()), schemaRef(provided.getResponse()), provided.getHandlerId(),
                    provided.getScopePolicyRef(), provided.getAccessPolicyRef(), provided.getTimeoutPolicyRef(),
                    provided.getConcurrencyPolicyRef()));
            }
            for (PluginManifest.ContractRef consumed : manifest.getQueries().getConsumes()) {
                builder.consumedQuery(new PluginRuntimeDescriptor.ConsumedQuery(consumed.getQueryType(),
                    BrixRange.parse(consumed.getVersionRange()), consumed.getRequired(), consumed.getTimeoutPolicyRef(),
                    consumed.getRetryPolicyRef()));
            }
            for (PluginManifest.ContractRef provided : manifest.getCommands().getProvides()) {
                builder.providedCommand(new PluginRuntimeDescriptor.ProvidedCommand(provided.getCommandType(),
                    provided.getHandlerId(), provided.getRetryPolicyRef(), provided.getTimeoutPolicyRef(),
                    provided.getConcurrencyPolicyRef(), provided.getScopePolicyRef(), provided.getAccessPolicyRef(),
                    provided.getIdempotencyPolicyRef(), schemaRef(provided.getRequest())));
            }
            for (PluginManifest.ContractRef consumed : manifest.getCommands().getConsumes()) {
                builder.consumedCommand(new PluginRuntimeDescriptor.ConsumedCommand(consumed.getCommandType(),
                    BrixRange.parse(consumed.getVersionRange()), consumed.getRequired()));
            }
            for (PluginManifest.Task task : manifest.getTasks().getProvides()) {
                builder.providedTask(new PluginRuntimeDescriptor.ProvidedTask(task.getTaskId(), task.getHandlerId(),
                    task.getScopePolicyRef(), task.getExecutionIdentityPolicyRef(), task.getTriggerPolicyRef(),
                    task.getTimeoutPolicyRef(), task.getConcurrencyPolicyRef(), task.getRetryPolicyRef(),
                    task.getIdempotencyPolicyRef(), task.getTransaction()));
            }
            if (manifest.getData() != null) {
                builder.data(
                    manifest.getData().getStorageId(),
                    manifest.getData().getOutbox(),
                    manifest.getData().getInbox());
            }
            for (PluginManifest.EventPublish publish : manifest.getEvents().getPublishes()) {
                builder.eventPublication(new PluginRuntimeDescriptor.EventPublication(publish.getEventType(),
                    publish.getVersion(), EventReliability.valueOf(publish.getReliability()), publish.getSchemaRef()));
            }
            for (PluginManifest.EventSubscribe subscribe : manifest.getEvents().getSubscribes()) {
                builder.eventSubscription(new PluginRuntimeDescriptor.EventSubscription(subscribe.getSubscriptionId(),
                    subscribe.getEventType(), BrixRange.parse(subscribe.getSchemaRange()), subscribe.getHandlerId(),
                    subscribe.getRetryPolicyRef(), subscribe.getIdempotencyPolicyRef(), subscribe.getScopePolicyRef(),
                    subscribe.getTimeoutPolicyRef(), subscribe.getConcurrencyPolicyRef(),
                    subscribe.getPublisherPolicyRef()));
            }
            if (manifest.getInternalContracts() != null) {
                for (PluginManifest.ProvidedInternalContract contract
                        : manifest.getInternalContracts().getProvides()) {
                    builder.providedInternalContract(new PluginRuntimeDescriptor.ProvidedInternalContract(
                        contract.getContractId(),
                        contract.getContractType(),
                        contract.getContractVersion(),
                        contract.getProviderId(),
                        contract.getOwner(),
                        Set.copyOf(contract.getReplayableWrites())));
                }
            }
            for (PluginManifest.Route route : manifest.getEndpoints().getProvides()) {
                builder.endpoint(endpoint(manifest.pluginId(), route));
            }
            for (PluginManifest.ExternalService service : manifest.getExternalServices()) {
                builder.externalService(externalService(manifest.pluginId(), service));
            }
            for (PluginManifest.Permission permission : manifest.getPermissions()) {
                builder.permission(permission.getId(), grants(permission));
            }
            return builder.build();
        } catch (IOException e) {
            throw new PluginRuntimeException("Failed to read plugin manifest " + manifestUrl, e);
        }
    }

    /** Root BRX-RS-MANIFEST-017, MANIFEST-018: an endpoint the runtime cannot serve as declared stops the host. */
    static PluginRuntimeDescriptor.EndpointDeclaration endpoint(String pluginId, PluginManifest.Route route) {
        try {
            return new PluginRuntimeDescriptor.EndpointDeclaration(
                route.getEndpointId(),
                route.getMethod(),
                route.getPath(),
                route.getHandlerId(),
                accessPolicy(pluginId, route),
                contract(route));
        } catch (IllegalArgumentException e) {
            throw new PluginRuntimeException("Plugin '" + pluginId + "' declares an invalid endpoint '"
                + route.getEndpointId() + "': " + e.getMessage(), e);
        }
    }

    private static EndpointContract contract(PluginManifest.Route route) {
        return new EndpointContract(schemaRef(route.getRequest()),
            schemaRef(route.getResponse()), status(route.getResponse()),
            (String) route.getTimeout().get("policyRef"), replay(route));
    }

    /** Root BRX-RS-MANIFEST-018; standard-link plan point 10a: how the runtime replays the endpoint's results. */
    private static EndpointContract.Replay replay(PluginManifest.Route route) {
        if (!route.replaysResults()) {
            return null;
        }
        return new EndpointContract.Replay(route.getHandlerId(),
            EndpointPolicies.retention((String) route.getIdempotency().get("retentionPolicyRef")));
    }

    /** Root BRX-RS-MANIFEST-026; standard-link plan L8.2: a policy the runtime does not know stops the host. */
    private static ExternalServiceDeclaration externalService(String pluginId,
            PluginManifest.ExternalService service) {
        try {
            return new ExternalServiceDeclaration(service.getId(),
                service.getBaseUrlRef(), service.getAuthPolicyRef(), service.getTimeoutPolicyRef(),
                service.getRetryPolicyRef(), service.getConcurrencyPolicyRef());
        } catch (IllegalArgumentException e) {
            throw new PluginRuntimeException("Plugin '" + pluginId + "' declares an invalid external service: "
                + e.getMessage(), e);
        }
    }

    /** The status a successful endpoint answers with (standard-link plan L7.3): 200 unless it names another. */
    private static int status(Map<String, Object> response) {
        Object status = response.get("status");
        return status instanceof Number number ? number.intValue() : 200;
    }

    private static EndpointAccessPolicy accessPolicy(String pluginId, PluginManifest.Route route) {
        EndpointAccessPolicy policy = EndpointAccessPolicy.fromDeclaration(
            route.getAuthentication(),
            route.getAuthorization(),
            route.getTenantContext());
        if (policy.tokenPolicy() == EndpointAccessPolicy.TokenPolicy.BOOTSTRAP_SETUP) {
            // super-admin 4.0.1 SA-7: the bootstrap session is the platform's, for its bootstrap entries only.
            throw new PluginRuntimeException("Plugin '" + pluginId + "' endpoint '" + route.getEndpointId()
                + "' declares authentication.policyRef 'bootstrap-setup', which only a platform operational module "
                + "may declare");
        }
        if (policy.tenantSourcePolicy().isPresent() && !TenantAccessPolicy.OWNER.equals(pluginId)) {
            // Multi-tenant §6.4: a registered cross-tenant access is its owner's.
            throw new PluginRuntimeException("Plugin '" + pluginId + "' endpoint '" + route.getEndpointId()
                + "' declares tenantContext.sourcePolicyRef '" + policy.tenantSourcePolicy().get().id()
                + "', which only " + TenantAccessPolicy.OWNER + " may declare");
        }
        return policy;
    }

    private static List<TenantGrantTable.Grant> grants(PluginManifest.Permission permission) {
        return permission.getGrants().stream()
            .map(grant -> new TenantGrantTable.Grant(grant.getRole(), grant.getScope()))
            .toList();
    }

    private static List<String> capabilityIds(List<PluginManifest.CapabilityRef> refs) {
        return refs.stream().map(PluginManifest.CapabilityRef::getId).toList();
    }

    private static String schemaRef(Map<String, Object> schema) {
        return (String) schema.get("schemaRef");
    }
}
