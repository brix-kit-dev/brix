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

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.PackageMatcher;
import com.tngtech.archunit.lang.ArchRule;
import io.brix.architecture.guard.ArchitectureLayers;

/**
 * Of the platform's modules a plugin uses only what they publish for plugins, the {@code api} package of a module
 * (root §3.2, BRX-RS-LAYER-004, BRX-RS-MANIFEST-016): no entity, repository or service of theirs (multi-tenant T-23,
 * T-24), no internal contract, nothing of platform-admin, whose entries check who may call them, and no library of the
 * platform. What a plugin needs of a platform module it asks for with a typed query or command of that module's
 * contract, or takes as a capability from its {@code PluginContext}.
 *
 * <p>The rule checks every class outside {@value ArchitectureLayers#PLATFORM_ROOT}, whatever its package, so a plugin
 * with a root of its own too. It has nothing to check in the platform's own modules (standard-link plan, convergence
 * list, point 45x-2, D369).</p>
 *
 * @author Brix Architecture Team
 * @since 3.3.0
 */
public final class NoPlatformInternalsRule {

    /** What a platform module publishes for plugins, such as {@code io.brix.platform.tenant.api}. */
    private static final PackageMatcher PUBLISHED = PackageMatcher.of("io.brix.platform.*.api..");

    private static final PackageMatcher PLATFORM = PackageMatcher.of(ArchitectureLayers.PLATFORM_ROOT);

    private NoPlatformInternalsRule() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Refuses in a plugin's class every type of the platform's modules outside their {@code api} packages.
     *
     * @return ArchUnit rule instance
     */
    public static ArchRule rule() {
        return noClasses()
                .that().resideOutsideOfPackage(ArchitectureLayers.PLATFORM_ROOT)
                .should().dependOnClassesThat(DescribedPredicate.describe(
                        "are a platform module's own, outside its api package", NoPlatformInternalsRule::unpublished))
                .because("root §3.2, BRX-RS-LAYER-004: a plugin uses of the platform's modules only their published "
                        + "contracts. Ask with a typed query or command of the module's api, such as "
                        + "platform-tenant.tenant-reference of platform-tenant-api, or take a capability from the "
                        + "PluginContext")
                .allowEmptyShould(true);
    }

    private static boolean unpublished(JavaClass type) {
        String packageName = type.getBaseComponentType().getPackageName();
        return PLATFORM.matches(packageName) && !PUBLISHED.matches(packageName);
    }
}
