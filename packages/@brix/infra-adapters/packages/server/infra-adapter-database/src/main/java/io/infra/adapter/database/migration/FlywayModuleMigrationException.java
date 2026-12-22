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
package io.infra.adapter.database.migration;

/**
 * A module's migration failed, which stops the host, whether the host requires the module or not. The message names the
 * module or its messaging table; the cause is Flyway's.
 *
 * @author Brix Platform Authors
 * @since 3.1.0
 * @see FlywayModuleMigrationRunner
 */
public class FlywayModuleMigrationException extends RuntimeException {

    /**
     * Constructs a new migration exception with the specified detail message and cause.
     *
     * @param message the detail message including the module name and error description
     * @param cause   the underlying exception from the Flyway migration
     */
    public FlywayModuleMigrationException(String message, Throwable cause) {
        super(message, cause);
    }
}
