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

/**
 * Manifest Validation Exception.
 *
 * <p>Thrown when manifest validation fails.</p>
 *
 * @author Runtime SDK Team
 * @since 3.0.0
 */
public class ManifestValidationException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates a manifest validation exception.
     *
     * @param pluginId the plugin whose manifest is refused, or {@code null} when the manifest does not say
     * @param validationResult the violations, which the message names one by one
     */
    public ManifestValidationException(String pluginId, ValidationResult validationResult) {
        super("The manifest of plugin '" + (pluginId == null ? "?" : pluginId) + "' is refused. "
            + validationResult.getErrorMessage());
    }
}
