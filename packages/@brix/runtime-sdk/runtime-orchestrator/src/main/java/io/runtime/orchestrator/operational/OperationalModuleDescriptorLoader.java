/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.operational;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;

import io.runtime.manifest.version.BrixRange;
import io.runtime.orchestrator.endpoint.EndpointAccessPolicy;
import io.runtime.orchestrator.endpoint.EndpointContract;
import io.runtime.orchestrator.endpoint.EndpointPolicies;

/**
 * Strict loader for the unique platform operational descriptor.
 *
 * @author Runtime SDK Team
 * @since 3.0.10
 */
public final class OperationalModuleDescriptorLoader {

    /** Active descriptor path. */
    public static final String DESCRIPTOR_RESOURCE = "META-INF/brix/platform-operational.yaml";
    /** Bundled strict descriptor schema. */
    public static final String SCHEMA_RESOURCE = "META-INF/schemas/platform-operational.schema.json";

    private final ObjectMapper yamlMapper = YAMLMapper.builder().configureForJackson2().build();
    private final Schema schema;

    /**
     * Creates a loader using the Runtime class loader for the bundled schema.
     */
    public OperationalModuleDescriptorLoader() {
        InputStream input = OperationalModuleDescriptorLoader.class.getClassLoader()
            .getResourceAsStream(SCHEMA_RESOURCE);
        if (input == null) {
            throw new OperationalRuntimeException(
                "operational.schema.missing",
                "Bundled operational descriptor schema is missing");
        }
        this.schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(input);
    }

    /**
     * Loads and validates a descriptor URL.
     *
     * @param descriptorUrl descriptor URL
     * @return validated descriptor
     */
    public OperationalModuleDescriptor load(URL descriptorUrl) {
        try (InputStream input = descriptorUrl.openStream()) {
            JsonNode root = yamlMapper.readTree(input);
            List<com.networknt.schema.Error> errors = schema.validate(root);
            if (!errors.isEmpty()) {
                String detail = errors.stream().map(com.networknt.schema.Error::toString).sorted()
                    .collect(Collectors.joining("; "));
                throw new OperationalRuntimeException(
                    "operational.descriptor.invalid",
                    "Invalid platform operational descriptor: " + detail);
            }
            return map(root);
        } catch (IOException | JacksonException e) {
            throw new OperationalRuntimeException(
                "operational.descriptor.unreadable",
                "Unable to read platform operational descriptor",
                e);
        }
    }

    private OperationalModuleDescriptor map(JsonNode root) {
        JsonNode metadata = root.path("metadata");
        JsonNode contracts = root.path("internalContracts");
        Map<String, OperationalModuleDescriptor.EndpointDeclaration> endpoints = new LinkedHashMap<>();
        for (JsonNode node : root.path("endpoints").path("provides")) {
            OperationalModuleDescriptor.EndpointDeclaration declaration = endpoint(node);
            endpoints.put(declaration.endpointId(), declaration);
        }
        Map<String, OperationalModuleDescriptor.TaskDeclaration> tasks = new LinkedHashMap<>();
        for (JsonNode node : root.path("tasks").path("provides")) {
            OperationalModuleDescriptor.TaskDeclaration declaration =
                new OperationalModuleDescriptor.TaskDeclaration(
                    text(node, "taskId"),
                    text(node, "handlerId"),
                    text(node, "scopePolicyRef"),
                    text(node, "executionIdentityPolicyRef"),
                    text(node, "triggerPolicyRef"),
                    text(node, "timeoutPolicyRef"),
                    text(node, "concurrencyPolicyRef"),
                    text(node, "retryPolicyRef"),
                    text(node, "idempotencyPolicyRef"));
            tasks.put(declaration.taskId(), declaration);
        }
        return new OperationalModuleDescriptor(
            new OperationalModuleIdentity(
                text(metadata, "id"),
                text(metadata, "version"),
                text(metadata, "owner")),
            range(root.path("runtime"), "supportedRange"),
            stream(contracts.path("provides")).map(node ->
                new OperationalModuleDescriptor.ProvidedInternalContract(
                    text(node, "contractId"),
                    text(node, "contractType"),
                    text(node, "contractVersion"),
                    text(node, "providerId"),
                    text(node, "owner"))).toList(),
            stream(contracts.path("requires")).map(node ->
                new OperationalModuleDescriptor.RequiredInternalContract(
                    text(node, "contractId"),
                    text(node, "contractType"),
                    range(node, "versionRange"),
                    node.path("required").asBoolean(),
                    text(node, "privilegeAllowlistRef"))).toList(),
            stream(root.path("privileges").path("allowlist")).map(JsonNode::asString).collect(Collectors.toSet()),
            endpoints,
            tasks);
    }

    private OperationalModuleDescriptor.EndpointDeclaration endpoint(JsonNode node) {
        try {
            return new OperationalModuleDescriptor.EndpointDeclaration(
                text(node, "endpointId"),
                text(node, "method"),
                text(node, "path"),
                text(node, "handlerId"),
                EndpointAccessPolicy.fromDeclaration(
                    section(node, "authentication"),
                    section(node, "authorization"),
                    section(node, "tenantContext")),
                // Idempotency design D78: the schemas and the status count as a plugin's do, and the handler, typed as
                // every endpoint's is, is held to them (convergence list point 45k-2a).
                new EndpointContract(
                    node.path("request").path("schemaRef").asString(""),
                    node.path("response").path("schemaRef").asString(""),
                    node.path("response").path("status").asInt(200),
                    node.path("timeout").path("policyRef").asString(""),
                    replay(node)));
        } catch (IllegalArgumentException e) {
            throw new OperationalRuntimeException(
                "operational.descriptor.invalid",
                "Invalid platform operational endpoint '" + text(node, "endpointId") + "': " + e.getMessage(),
                e);
        }
    }

    /**
     * Root BRX-RS-MANIFEST-018; idempotency design D72, D79: optional is not provided, and a required endpoint names the
     * one internal contract it writes through, whose owner keeps the record, and how long the record is kept. An
     * endpoint without results to replay names neither (standard-link plan D300).
     */
    private static EndpointContract.Replay replay(JsonNode endpoint) {
        JsonNode idempotency = endpoint.path("idempotency");
        String mode = idempotency.path("mode").asString("");
        if ("optional".equals(mode)) {
            throw new IllegalArgumentException("idempotency optional is not provided; declare required, or not-applicable "
                + "and keep the handler idempotent by its business key");
        }
        if (!"required".equals(mode)) {
            for (String field : List.of("retentionPolicyRef", "writeContract")) {
                if (idempotency.has(field)) {
                    throw new IllegalArgumentException("idempotency." + field + " is about results the runtime "
                        + "replays: declare idempotency.mode required, or no " + field);
                }
            }
            return null;
        }
        String writeContract = idempotency.path("writeContract").asString("");
        if (writeContract.isBlank()) {
            throw new IllegalArgumentException("idempotency required needs idempotency.writeContract: the record goes "
                + "with the endpoint's one write through an internal contract");
        }
        return new EndpointContract.Replay(text(endpoint, "handlerId"),
            EndpointPolicies.retention(idempotency.path("retentionPolicyRef").asString("")), writeContract.trim(), null);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> section(JsonNode endpoint, String name) {
        JsonNode section = endpoint.path(name);
        return section.isObject() ? yamlMapper.convertValue(section, Map.class) : null;
    }

    private static java.util.stream.Stream<JsonNode> stream(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false);
    }

    private static String text(JsonNode node, String field) {
        return node.path(field).asString();
    }

    private static BrixRange range(JsonNode node, String field) {
        try {
            return BrixRange.parse(text(node, field));
        } catch (IllegalArgumentException e) {
            throw new OperationalRuntimeException(
                "operational.descriptor.invalid",
                "Invalid platform operational descriptor: " + field + ": " + e.getMessage(),
                e);
        }
    }
}
