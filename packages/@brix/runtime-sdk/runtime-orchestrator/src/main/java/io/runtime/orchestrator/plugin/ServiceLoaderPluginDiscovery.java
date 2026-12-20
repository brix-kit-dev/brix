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
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;

import io.runtime.manifest.loader.PluginManifestLoader;
import io.runtime.manifest.validation.PluginManifestValidator;
import io.runtime.sdk.plugin.BrixPlugin;

/**
 * Discovers backend plugin providers through Java {@link ServiceLoader}.
 *
 * <p>The Runtime Shell v3.0.10 baseline requires backend plugin-server artifacts
 * to publish exactly one {@link BrixPlugin} provider in
 * {@code META-INF/services/io.runtime.sdk.plugin.BrixPlugin}. This class only
 * discovers providers already present on the Host classpath; it never uses
 * Spring component scanning to find plugin entry points.</p>
 *
 * <p>A plugin is declared by one file, {@value PluginManifestValidator#ACTIVE_MANIFEST_RESOURCE} (root
 * BRX-RS-MANIFEST-001, MANIFEST-003). A manifest at another place, in JSON or in YAML, is a second declaration or that
 * of a plugin nobody runs, and nothing reads it: a host with one on its class path does not start. Neither does a host
 * with the manifest of a {@code plugin-server} artifact that publishes no provider (MANIFEST-011).</p>
 *
 * @author Runtime SDK Team
 * @since 3.0.10
 */
public final class ServiceLoaderPluginDiscovery {

    private static final List<String> OTHER_MANIFEST_PLACES = List.of(
        "META-INF/plugin-manifest.json",
        "META-INF/plugin-manifest.yaml",
        "META-INF/plugin-manifest.yml",
        "META-INF/brix/plugin-manifest.json",
        "META-INF/brix/plugin-manifest.yml");

    private static final String PROVIDERS = "META-INF/services/" + BrixPlugin.class.getName();

    private static final String PLUGIN_SERVER = "plugin-server";

    private final ClassLoader classLoader;

    /**
     * Creates discovery using the current thread context class loader.
     */
    public ServiceLoaderPluginDiscovery() {
        this(Thread.currentThread().getContextClassLoader());
    }

    /**
     * Creates discovery using an explicit class loader.
     *
     * @param classLoader class loader used to locate ServiceLoader providers
     */
    public ServiceLoaderPluginDiscovery(ClassLoader classLoader) {
        this.classLoader = classLoader != null ? classLoader : BrixPlugin.class.getClassLoader();
    }

    /**
     * Finds all {@link BrixPlugin} providers visible to the configured class loader.
     *
     * @return discovered plugin providers in ServiceLoader order
     * @throws PluginRuntimeException if provider metadata or construction fails, an artifact on the class path has a
     *     plugin manifest at another place than {@value PluginManifestValidator#ACTIVE_MANIFEST_RESOURCE}, or a
     *     {@code plugin-server} artifact has its manifest but publishes no provider
     */
    public List<BrixPlugin> discover() {
        refuseManifestsAtOtherPlaces();
        List<BrixPlugin> plugins = providers();
        refuseManifestsWithoutTheirPlugin(plugins);
        return plugins;
    }

    private List<BrixPlugin> providers() {
        try {
            ServiceLoader<BrixPlugin> loader = ServiceLoader.load(BrixPlugin.class, classLoader);
            List<BrixPlugin> plugins = new ArrayList<>();
            for (BrixPlugin plugin : loader) {
                plugins.add(Objects.requireNonNull(plugin, "ServiceLoader returned a null BrixPlugin"));
            }
            return List.copyOf(plugins);
        } catch (ServiceConfigurationError e) {
            throw new PluginRuntimeException("Failed to discover BrixPlugin providers via ServiceLoader", e);
        }
    }

    private void refuseManifestsAtOtherPlaces() {
        List<URL> found = new ArrayList<>();
        for (String place : OTHER_MANIFEST_PLACES) {
            found.addAll(onClassPath(place));
        }
        if (!found.isEmpty()) {
            throw new PluginRuntimeException("A plugin is declared in "
                + PluginManifestValidator.ACTIVE_MANIFEST_RESOURCE + " and nowhere else, but the class path holds "
                + found + "; remove each file, or the artifact it came with");
        }
    }

    /**
     * Without its plugin nothing serves what a manifest declares, while its migrations still run. The manifest of a
     * plugin without a server, such as a UI-only one, needs no provider (root BRX-RS-MANIFEST-010).
     */
    private void refuseManifestsWithoutTheirPlugin(List<BrixPlugin> plugins) {
        List<URL> found = onClassPath(PluginManifestValidator.ACTIVE_MANIFEST_RESOURCE).stream()
            .filter(manifest -> plugins.stream()
                .noneMatch(plugin -> ClasspathPluginRuntimeDescriptorResolver.isManifestOf(manifest, plugin)))
            .filter(ServiceLoaderPluginDiscovery::declaresAServer)
            .toList();
        if (!found.isEmpty()) {
            throw new PluginRuntimeException("The class path holds the manifest of a " + PLUGIN_SERVER
                + " artifact that publishes no BrixPlugin: " + found + "; name the plugin's class in the artifact's "
                + PROVIDERS + ", or remove the artifact");
        }
    }

    private static boolean declaresAServer(URL manifest) {
        try (InputStream content = manifest.openStream()) {
            return new PluginManifestLoader().load(content).getModules().stream()
                .anyMatch(module -> PLUGIN_SERVER.equals(module.getModuleKind()));
        } catch (IOException e) {
            throw new PluginRuntimeException("Failed to read plugin manifest " + manifest, e);
        }
    }

    private List<URL> onClassPath(String resource) {
        try {
            return Collections.list(classLoader.getResources(resource));
        } catch (IOException e) {
            throw new PluginRuntimeException("Failed to scan classpath for " + resource, e);
        }
    }
}
