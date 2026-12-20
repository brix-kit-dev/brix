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
package io.runtime.manifest.version;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.Collections;
import java.util.List;
import java.util.Properties;

/**
 * The version of an artifact of the runtime, as the artifact on a host's class path says it.
 *
 * <p>A plugin names the versions of {@code runtime-sdk-api} it supports (root BRX-RS-CAP-012, CAP-016), an operational
 * module those of {@code runtime-orchestrator} (root BRX-RS-HOST-017). Both artifacts say their version in a file their
 * build writes, {@code META-INF/brix/<artifactId>.properties}. No setting names a version, so a host cannot claim to be
 * another runtime than the one it carries.</p>
 */
public final class ArtifactVersion {

    private ArtifactVersion() {
    }

    /**
     * Reads the version of an artifact.
     *
     * @param artifactId the artifact's id, such as {@code runtime-sdk-api}
     * @param classLoader the class loader that reads the host's class path
     * @return the version
     * @throws IllegalStateException when the class path carries none or more than one of the artifact, or the one does
     *         not say its version
     */
    public static SemVer read(String artifactId, ClassLoader classLoader) {
        String resource = "META-INF/brix/" + artifactId + ".properties";
        try {
            List<URL> found = Collections.list(classLoader.getResources(resource));
            if (found.size() != 1) {
                throw new IllegalStateException("A host carries exactly one " + artifactId
                    + ", which says its version in " + resource + "; on this class path: " + found);
            }
            Properties properties = new Properties();
            try (InputStream in = found.get(0).openStream()) {
                properties.load(in);
            }
            String version = properties.getProperty("version");
            if (!SemVer.isVersion(version)) {
                throw new IllegalStateException(found.get(0) + " does not say the artifact's version: " + version);
            }
            return SemVer.parse(version);
        } catch (IOException e) {
            throw new IllegalStateException("The version of " + artifactId + " cannot be read from " + resource, e);
        }
    }
}
