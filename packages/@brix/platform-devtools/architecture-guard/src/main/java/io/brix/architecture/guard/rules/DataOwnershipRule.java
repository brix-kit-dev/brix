/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.architecture.guard.rules;

import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import io.brix.architecture.guard.ArchitectureLayers;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;

/**
 * Data Ownership Rules - Red Line 8.
 *
 * <p>A data owner, a plugin or a platform module, reads and writes its own data alone. This rule keeps it from another
 * owner's repositories; {@link NoDirectPluginDependencyRule} and {@link NoPlatformInternalsRule} keep a plugin from
 * everything else of another plugin and of the platform but their published contracts. What it needs of another
 * owner's data it asks for with a typed query, or receives as events.</p>
 *
 * <h2>Source</h2>
 * Amazon Two-Pizza Team / Netflix Data Mesh
 *
 * @author Brix Architecture Team
 * @since 3.1.0
 */
public final class DataOwnershipRule {

    private DataOwnershipRule() {
        throw new UnsupportedOperationException("Utility class");
    }

    // ==================== Rules ====================

    /**
     * No repository access across owner boundaries.
     *
     * <p>A plugin or platform class may not use another owner's Repository type. Same-owner repositories remain
     * allowed. The rule checks every class the module's test imports, whatever its package, and fails when the test
     * imports none; it used to look only at packages named {@code core}, {@code service} or {@code app} (standard-link
     * plan queue item 21, 21b, D173).</p>
     *
     * @return ArchUnit rule instance
     */
    public static ArchRule noCrossPluginRepositoryAccess() {
        return classes()
                .should(notDependOnForeignRepository())
                .because("A-8/Phase 4: cross-Owner Repository access is forbidden; use typed contracts or events");
    }

    private static ArchCondition<JavaClass> notDependOnForeignRepository() {
        return new ArchCondition<>("not depend on another Data Owner repository") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                String originOwner = ownerPrefix(item.getPackageName());
                if (originOwner.isBlank()) {
                    return;
                }
                for (Dependency dependency : item.getDirectDependenciesFromSelf()) {
                    JavaClass target = dependency.getTargetClass();
                    if (!target.getSimpleName().endsWith("Repository")) {
                        continue;
                    }
                    String targetOwner = ownerPrefix(target.getPackageName());
                    if (!targetOwner.isBlank() && !originOwner.equals(targetOwner)) {
                        events.add(SimpleConditionEvent.violated(item,
                            item.getName() + " depends on foreign repository " + target.getName()));
                    }
                }
            }
        };
    }

    /**
     * Returns the Data Owner of a package: its plugin ({@link ArchitectureLayers#pluginOf(String)}) or its
     * platform-commons module ({@code io.brix.platform.<module>}), or an empty string for anything else.
     */
    private static String ownerPrefix(String packageName) {
        String plugin = ArchitectureLayers.pluginOf(packageName);
        if (plugin != null) {
            return plugin;
        }
        String[] segments = packageName.split("\\.");
        if (segments.length >= 4 && packageName.startsWith("io.brix.platform.")) {
            return join(segments, 0, 4);
        }
        return "";
    }

    private static String join(String[] segments, int startInclusive, int endExclusive) {
        StringBuilder builder = new StringBuilder();
        for (int index = startInclusive; index < endExclusive; index++) {
            if (builder.length() > 0) {
                builder.append('.');
            }
            builder.append(segments[index]);
        }
        return builder.toString();
    }
}
