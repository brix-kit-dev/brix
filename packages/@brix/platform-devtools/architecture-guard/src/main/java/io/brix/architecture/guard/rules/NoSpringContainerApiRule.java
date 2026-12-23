/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.architecture.guard.rules;

import com.tngtech.archunit.lang.ArchRule;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import io.brix.architecture.guard.ArchitectureLayers;

/**
 * No Spring Container API Dependency Rule.
 *
 * <p>Business code must not directly use ApplicationContext, BeanFactory, etc.
 * A class takes its dependencies in its constructor, and a plugin its capabilities from its PluginContext.</p>
 *
 * @since 3.1.0
 */
public final class NoSpringContainerApiRule {

    private NoSpringContainerApiRule() {}

    public static ArchRule rule() {
        return noClasses()
                .should().dependOnClassesThat()
                .haveFullyQualifiedName(ArchitectureLayers.APPLICATION_CONTEXT)
                .orShould().dependOnClassesThat()
                .haveFullyQualifiedName(ArchitectureLayers.BEAN_FACTORY)
                .because("Direct Spring container API usage (ApplicationContext/BeanFactory) is forbidden. " +
                        "Take dependencies in the constructor and capabilities from the PluginContext");
    }
}
