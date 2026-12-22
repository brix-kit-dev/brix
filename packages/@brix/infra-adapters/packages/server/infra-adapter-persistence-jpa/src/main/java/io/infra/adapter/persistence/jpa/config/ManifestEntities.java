/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.persistence.jpa.config;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.core.type.classreading.CachingMetadataReaderFactory;
import org.springframework.core.type.classreading.MetadataReaderFactory;

import io.runtime.manifest.loader.PluginManifestLoader;
import io.runtime.manifest.model.PluginManifest;
import io.runtime.manifest.validation.PluginManifestValidator;
import io.runtime.sdk.capability.PersistenceCapability;

/**
 * The mapped types of every Owner whose manifest declares {@link PersistenceCapability} (root BRX-RS-DATA-027; Kafka
 * design §14 K18): the entities, embeddables, mapped superclasses and converters among the classes packaged with its
 * manifest and those of the artifacts its manifest lists under {@code modules}, the same rule the owner directory uses
 * to tell which Owner a class belongs to.
 */
final class ManifestEntities {

    private static final List<String> MAPPING_ANNOTATIONS = List.of(
        "jakarta.persistence.Entity",
        "jakarta.persistence.Embeddable",
        "jakarta.persistence.MappedSuperclass",
        "jakarta.persistence.Converter");

    private ManifestEntities() {
    }

    /**
     * Returns the names of the Owners' mapped types.
     *
     * @param classLoader where the plugin manifests and classes are
     * @return class names
     */
    static Set<String> of(ClassLoader classLoader) {
        PluginManifestLoader loader = new PluginManifestLoader();
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver(classLoader);
        MetadataReaderFactory readers = new CachingMetadataReaderFactory(resolver);
        Set<String> types = new TreeSet<>();
        try {
            for (URL resource : Collections.list(classLoader.getResources(PluginManifestValidator.ACTIVE_MANIFEST_RESOURCE))) {
                PluginManifest manifest;
                try (InputStream input = resource.openStream()) {
                    manifest = loader.load(input);
                }
                if (!declaresPersistence(manifest)) {
                    continue;
                }
                for (String root : roots(classLoader, resource, manifest)) {
                    for (Resource type : resolver.getResources(root + "**/*.class")) {
                        AnnotationMetadata metadata = readers.getMetadataReader(type).getAnnotationMetadata();
                        if (MAPPING_ANNOTATIONS.stream().anyMatch(metadata::hasAnnotation)) {
                            types.add(metadata.getClassName());
                        }
                    }
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read the plugin manifests for their entities", e);
        }
        return types;
    }

    private static Set<String> roots(ClassLoader classLoader, URL manifestResource, PluginManifest manifest)
            throws IOException {
        Set<String> roots = new LinkedHashSet<>();
        roots.add(rootOf(manifestResource, PluginManifestValidator.ACTIVE_MANIFEST_RESOURCE));
        List<PluginManifest.Module> modules = manifest.getModules() == null ? List.of() : manifest.getModules();
        for (PluginManifest.Module module : modules) {
            if (module.getGroupId() == null || module.getArtifactId() == null) {
                continue;
            }
            String pom = "META-INF/maven/" + module.getGroupId() + "/" + module.getArtifactId() + "/pom.properties";
            for (URL found : new ArrayList<>(Collections.list(classLoader.getResources(pom)))) {
                roots.add(rootOf(found, pom));
            }
        }
        return roots;
    }

    private static String rootOf(URL resource, String path) {
        String url = resource.toExternalForm();
        return url.substring(0, url.length() - path.length());
    }

    private static boolean declaresPersistence(PluginManifest manifest) {
        if (manifest.getCapabilities() == null) {
            return false;
        }
        return declares(manifest.getCapabilities().getRequired()) || declares(manifest.getCapabilities().getOptional());
    }

    private static boolean declares(List<PluginManifest.CapabilityRef> references) {
        return references != null && references.stream().filter(Objects::nonNull).map(PluginManifest.CapabilityRef::getId)
            .anyMatch(PersistenceCapability.class.getName()::equals);
    }
}
