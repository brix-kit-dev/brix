/*
 * Copyright 2026 Brix Platform Authors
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
package io.brix.architecture.guard.rules;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import io.brix.architecture.guard.testsupport.CompiledModule;
import io.brix.platform.tenant.entity.TenantMemberRow;
import io.brix.samples.fixturealpha.core.AlphaTenantReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Proves that a plugin reaches nothing of the platform's modules but their {@code api} packages, whatever its own root,
 * and that the platform's own modules are not the rule's matter.
 */
class NoPlatformInternalsRuleTest {

    @TempDir
    private Path directory;

    @Test
    @DisplayName("An entity, a service, an internal contract, platform-admin and a library of the platform each fail")
    void whatAPlatformModuleKeepsFails() throws IOException {
        for (String kept : List.of("io.brix.platform.tenant.service.TenantProvisioningServiceImpl",
                "io.brix.platform.identity.internal.PlatformIdentityAdministration",
                "io.brix.platform.admin.handler.CreateSuperAdminHandler", "io.brix.platform.auth.jwt.JwtValidator",
                "io.brix.platform.common.exception.BusinessException", "io.brix.platform.tenant.apiary.Lookalike")) {
            for (String plugin : List.of("io.brix.samples.fixtureplugin.server.Reaches", "com.example.todo.Reaches")) {
                var module = CompiledModule.using(Files.createTempDirectory(directory, "module"), plugin, kept);

                AssertionError error = assertThrows(AssertionError.class,
                    () -> NoPlatformInternalsRule.rule().check(module), kept + " in " + plugin);
                assertTrue(error.getMessage().contains(kept), error.getMessage());
            }
        }
    }

    @Test
    @DisplayName("A plugin class that reads platform-tenant's member entity fails")
    void tenantEntityFails() {
        AssertionError error = assertThrows(AssertionError.class, () -> NoPlatformInternalsRule.rule()
            .check(new ClassFileImporter().importClasses(AlphaTenantReader.class)));
        assertTrue(error.getMessage().contains(TenantMemberRow.class.getName()), error.getMessage());
    }

    @Test
    @DisplayName("What a platform module publishes in its api package passes, and so does the runtime's contract")
    void publishedContractsPass() throws IOException {
        for (String published : List.of("io.brix.platform.tenant.api.TenantReference",
                "io.brix.platform.audit.api.query.AuditRecords", "io.runtime.sdk.capability.AuthCapability")) {
            var module = CompiledModule.using(Files.createTempDirectory(directory, "module"),
                "io.brix.samples.fixtureplugin.server.Asks", published);

            assertDoesNotThrow(() -> NoPlatformInternalsRule.rule().check(module), published);
        }
    }

    @Test
    @DisplayName("A platform module's own classes are not checked")
    void thePlatformsOwnModulesAreNotChecked() throws IOException {
        var module = CompiledModule.using(directory, "io.brix.platform.fixtureowner.service.Audits",
            "io.brix.platform.common.exception.BusinessException");

        assertDoesNotThrow(() -> NoPlatformInternalsRule.rule().check(module));
    }
}
