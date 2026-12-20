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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The places where a manifest breaks its schema or its rules. A manifest without any is valid.
 *
 * @author Runtime SDK Team
 * @since 3.0.0
 */
public class ValidationResult {

    private final List<ValidationError> errors = new ArrayList<>();

    /**
     * Checks if validation passed.
     *
     * @return true if there are no errors
     */
    public boolean isValid() {
        return errors.isEmpty();
    }

    /**
     * Adds an error.
     *
     * @param field Field name
     * @param message Error message
     */
    public void addError(String field, String message) {
        errors.add(new ValidationError(field, message));
    }

    /**
     * Gets error list.
     *
     * @return Unmodifiable error list
     */
    public List<ValidationError> getErrors() {
        return Collections.unmodifiableList(errors);
    }

    /**
     * Gets error message.
     *
     * @return Formatted error message
     */
    public String getErrorMessage() {
        if (isValid()) {
            return "Validation passed";
        }

        StringBuilder sb = new StringBuilder("Validation failed with ");
        sb.append(errors.size()).append(" error(s):\n");

        for (ValidationError error : errors) {
            sb.append("  - [").append(error.getField()).append("] ").append(error.getMessage()).append("\n");
        }

        return sb.toString();
    }

    /**
     * Takes over another result's errors.
     *
     * @param other Another validation result
     */
    public void merge(ValidationResult other) {
        errors.addAll(other.errors);
    }

    @Override
    public String toString() {
        return getErrorMessage();
    }
}
