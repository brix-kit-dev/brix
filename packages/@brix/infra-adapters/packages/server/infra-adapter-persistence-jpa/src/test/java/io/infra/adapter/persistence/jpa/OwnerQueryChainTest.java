/*
 * Copyright 2026 Brix Authors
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
package io.infra.adapter.persistence.jpa;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.runtime.manifest.loader.PluginManifestLoader;

/**
 * The longest chain of queries the active manifests declare, from which the connections follow that the pool keeps for
 * nested work (query design §5.8 item 6; standard-link plan queue item 43, D275).
 */
class OwnerQueryChainTest {

    private static final int MAX_DEPTH = 4;
    private static final String PROVIDED = "request: {schemaRef: 'brix://schemas/any/find/1.0.0'}, "
        + "response: {schemaRef: 'brix://schemas/any/found/1.0.0'}, handlerId: any.v1, scopePolicyRef: query-caller-tenant, "
        + "accessPolicyRef: declared-consumers, timeoutPolicyRef: query-interactive, concurrencyPolicyRef: query-standard";
    private static final String CONSUMED = "versionRange: '>=1.0.0 <2.0.0', required: false, "
        + "timeoutPolicyRef: query-interactive, retryPolicyRef: query-no-retry";

    @TempDir
    Path roots;

    @Test
    void withoutAConsumerThereIsNone() throws IOException {
        assertEquals(0, longest(plugin("orders", List.of("orders.find"), List.of())));
    }

    @Test
    void aQueryNobodyOnThisHostProvidesIsNotCounted() throws IOException {
        assertEquals(0, longest(plugin("orders", List.of(), List.of("shipping.find"))));
    }

    @Test
    void aProviderThatConsumesNothingEndsTheChain() throws IOException {
        assertEquals(1, longest(
            plugin("orders", List.of(), List.of("shipping.find", "stock.find")),
            plugin("shipping", List.of("shipping.find"), List.of()),
            plugin("stock", List.of("stock.find"), List.of())));
    }

    @Test
    void theLongestChainCounts() throws IOException {
        assertEquals(3, longest(
            plugin("orders", List.of(), List.of("stock.find", "shipping.find")),
            plugin("shipping", List.of("shipping.find"), List.of("stock.find")),
            plugin("stock", List.of("stock.find"), List.of("prices.find")),
            plugin("prices", List.of("prices.find"), List.of())));
    }

    @Test
    void queriesThatCanCallEachOtherGoAsDeepAsTheHostLetsThem() throws IOException {
        // Optional queries may form a circle; the runtime ends it at brix.query.max-depth.
        assertEquals(MAX_DEPTH, longest(
            plugin("orders", List.of("orders.find"), List.of("shipping.find")),
            plugin("shipping", List.of("shipping.find"), List.of("orders.find"))));
    }

    @Test
    void aHostWithoutQuerySettingsRunsNone() throws IOException {
        URL[] plugins = {plugin("orders", List.of(), List.of("stock.find")), plugin("stock", List.of("stock.find"), List.of())};
        try (URLClassLoader manifests = new URLClassLoader(plugins, null)) {
            assertEquals(0, new OwnerDirectory(manifests, new PluginManifestLoader()).longestQueryChain(0));
        }
    }

    private static int longest(URL... plugins) throws IOException {
        try (URLClassLoader manifests = new URLClassLoader(plugins, null)) {
            return new OwnerDirectory(manifests, new PluginManifestLoader()).longestQueryChain(MAX_DEPTH);
        }
    }

    private URL plugin(String pluginId, List<String> provides, List<String> consumes) throws IOException {
        Path manifest = roots.resolve(pluginId + "/META-INF/brix/plugin-manifest.yaml");
        Files.createDirectories(manifest.getParent());
        Files.writeString(manifest, """
            apiVersion: brix.io/v1
            kind: Plugin
            metadata:
              pluginId: %1$s
              name: %1$s
              version: 3.3.0
              vendor: Brix
              license: Apache-2.0
            runtime:
              compiledAgainst: 3.3.0
              supportedRange: ">=3.3.0 <4.0.0"
            modules:
              - groupId: io.brix
                artifactId: %1$s-server
                version: 3.3.0
                moduleKind: plugin-server
            endpoints:
              provides: []
            capabilities:
              required:
                - id: io.runtime.sdk.capability.QueryCapability
                  version: ">=3.2.0 <4.0.0"
              optional: []
            queries:
              provides:%2$s
              consumes:%3$s
            commands:
              provides: []
              consumes: []
            events:
              publishes: []
              subscribes: []
            tasks:
              provides: []
            """.formatted(pluginId, entries(provides, PROVIDED), entries(consumes, CONSUMED)));
        return roots.resolve(pluginId).toUri().toURL();
    }

    private static String entries(List<String> queries, String declaration) {
        return queries.isEmpty() ? " []" : queries.stream()
            .map(query -> "\n    - {queryType: " + query + ", " + declaration + "}")
            .collect(Collectors.joining());
    }
}
