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
package io.brix.architecture.guard.rules;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaAnnotation;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaEnumConstant;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.domain.JavaParameter;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * Rules for a plugin's api artifact, the module of {@code moduleKind=plugin-api} (root BRX-RS-MANIFEST-006): the
 * plugin's published contract, its Query, Command and Event schemas, their DTOs and the generated client entry, with
 * no implementation and no framework at run time. Other plugins compile against it, so whatever it uses becomes theirs.
 *
 * <p>{@code BrixArchitectureRules.pluginApiProfile()} runs them, next to the plugin profile.</p>
 *
 * @author Brix Architecture Team
 * @since 3.3.0
 */
public final class ApiContractRule {

    /**
     * The test resource of a module that lists, one fully qualified name per line, the classes
     * {@link #onlyContractTypes()} lets through because they already used more than the contract types when the rule
     * applied to them.
     */
    public static final String KNOWN_NON_CONTRACT_USERS = "META-INF/brix/guard/api-non-contract-users.txt";

    /** The interface of the capability package an api type may implement: the target tenant of an internal command. */
    public static final String TENANT_TARGET = "io.runtime.sdk.capability.TenantTarget";

    private static final String CAPABILITY_PACKAGE = "io.runtime.sdk.capability";

    private static final List<String> RUNTIME_SIDE_PACKAGES = List.of("io.runtime.sdk.plugin",
            "io.runtime.sdk.internalcontract", "io.runtime.sdk.capability.registry", "io.runtime.sdk.context",
            "io.runtime.sdk.support", "io.runtime.sdk.host", "io.runtime.sdk.tracing");

    private static final Set<String> RUNTIME_SIDE_ANNOTATIONS = Set.of("io.runtime.sdk.annotation.Module",
            "io.runtime.sdk.annotation.EventHandler");

    private static final DescribedPredicate<JavaClass> RUNTIME_SIDE = DescribedPredicate.describe(
            "are the runtime side of the L2A contract: the plugin SPI and its contexts, internal contract providers, "
                    + "capabilities, their handles and registry, the old runtime entry, the host and the tracing types",
            ApiContractRule::runtimeSide);

    private ApiContractRule() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Allows an api class only the contract types: the JDK's {@code java} packages, the L2A contract
     * ({@code io.runtime.sdk}) and the classes of its own module, the ones the test imports. Anything else fails, an
     * annotation-only library included: Spring and Spring Data, Jakarta APIs such as Bean Validation, Jackson,
     * Swagger, Hibernate, Lombok's {@code @Generated}, any other library, another plugin's classes, and the JDK's
     * {@code javax} packages. A class is judged by what it writes: an annotation counts with its type and the classes,
     * enum constants and annotations set on it, not with the defaults of its members, which belong to the annotation.
     * A class listed in {@value #KNOWN_NON_CONTRACT_USERS} of its module is let through, by this rule only, its nested
     * classes too.
     *
     * @return ArchUnit rule instance
     */
    public static ArchRule onlyContractTypes() {
        return classes()
                .should(new UseOnlyContractTypes(
                        KnownViolations.read(KNOWN_NON_CONTRACT_USERS, KnownViolations.classLoader())))
                .because("root BRX-RS-MANIFEST-006, §3.2, BRX-RS-LAYER-004: an api artifact publishes the plugin's "
                        + "contract, which other plugins compile against: the records and constants the contract "
                        + "generator writes from the schemas, over the JDK and the L2A contract types, with no framework "
                        + "or other library and no other plugin's classes. The schema is the contract's only source, and "
                        + "the dispatcher validates requests against it (BRX-RS-MANIFEST-024). A class that already used "
                        + "more is listed in " + KNOWN_NON_CONTRACT_USERS + " of its module, and the lists only shrink");
    }

    /**
     * Refuses in an api class the runtime side of the L2A contract, which only a plugin's running code uses: the plugin
     * SPI and its contexts ({@code io.runtime.sdk.plugin}: {@code BrixPlugin}, the handlers and their factories,
     * {@code PluginContext}, the invocations), an internal contract's provider binding
     * ({@code io.runtime.sdk.internalcontract}), the capabilities, their handles and their registry (the interfaces of
     * {@code io.runtime.sdk.capability} but {@value #TENANT_TARGET}, which an internal contract's command implements,
     * and {@code io.runtime.sdk.capability.registry}), the old runtime entry ({@code RuntimeContext},
     * {@code AbstractModule} and the rest of {@code io.runtime.sdk.support}, {@code @Module}, {@code @EventHandler}),
     * the host's types ({@code io.runtime.sdk.host}) and the invocation metrics ({@code io.runtime.sdk.tracing}). The
     * contract's own L2A types stay allowed: queries, commands, events, pages, errors and the value types of the
     * capability package.
     *
     * @return ArchUnit rule instance
     */
    public static ArchRule noRuntimeSide() {
        return noClasses()
                .should().dependOnClassesThat(RUNTIME_SIDE)
                .because("root BRX-RS-MANIFEST-006, BRX-RS-MANIFEST-011, BRX-RS-LAYER-005: an api artifact holds no "
                        + "implementation. A plugin's server and core implement its handlers and providers, get their "
                        + "capabilities from the PluginContext and run in the runtime; the api only describes the "
                        + "contract they serve");
    }

    private static boolean runtimeSide(JavaClass type) {
        JavaClass base = type.getBaseComponentType();
        String packageName = base.getPackageName();
        return RUNTIME_SIDE_PACKAGES.stream().anyMatch(root -> within(packageName, root))
                || RUNTIME_SIDE_ANNOTATIONS.contains(base.getName())
                || packageName.equals(CAPABILITY_PACKAGE) && base.isInterface() && !base.getName().equals(TENANT_TARGET);
    }

    private static boolean within(String packageName, String root) {
        return packageName.equals(root) || packageName.startsWith(root + ".");
    }

    /**
     * A class uses only the JDK's {@code java} packages, the L2A contract and its own module's classes, unless its module
     * lists it. Annotation dependencies are judged by what the class writes: ArchUnit also counts the defaults of an
     * annotation's members, which belong to the annotation, so they are set aside and the annotations are walked here.
     */
    private static final class UseOnlyContractTypes extends ArchCondition<JavaClass> {

        private static final String ANNOTATED_WITH = " is annotated with <";
        private static final String ANNOTATION_MEMBER = " has annotation member of type <";

        private final Set<String> known;
        private Set<String> module = Set.of();

        UseOnlyContractTypes(Set<String> known) {
            super("only use the JDK, the L2A contract and their own module's classes");
            this.known = known;
        }

        @Override
        public void init(Collection<JavaClass> allObjectsToTest) {
            module = allObjectsToTest.stream().map(JavaClass::getName).collect(Collectors.toUnmodifiableSet());
        }

        @Override
        public void check(JavaClass type, ConditionEvents events) {
            if (KnownViolations.listed(type.getName(), known)) {
                return;
            }
            for (Dependency dependency : type.getDirectDependenciesFromSelf()) {
                String description = dependency.getDescription();
                if (!description.contains(ANNOTATED_WITH) && !description.contains(ANNOTATION_MEMBER)
                        && refused(dependency.getTargetClass())) {
                    events.add(SimpleConditionEvent.violated(type, description));
                }
            }
            checkAnnotations(type, type.getDescription(), type.getAnnotations(), events);
            for (JavaField field : type.getFields()) {
                checkAnnotations(type, field.getDescription(), field.getAnnotations(), events);
            }
            for (JavaCodeUnit codeUnit : type.getCodeUnits()) {
                checkAnnotations(type, codeUnit.getDescription(), codeUnit.getAnnotations(), events);
                for (JavaParameter parameter : codeUnit.getParameters()) {
                    checkAnnotations(type, parameter.getDescription(), parameter.getAnnotations(), events);
                }
            }
        }

        private void checkAnnotations(JavaClass type, String where, Iterable<? extends JavaAnnotation<?>> annotations,
                ConditionEvents events) {
            for (JavaAnnotation<?> annotation : annotations) {
                if (refused(annotation.getRawType())) {
                    events.add(SimpleConditionEvent.violated(type, where + ANNOTATED_WITH
                            + annotation.getRawType().getName() + ">"));
                }
                checkMembers(type, where, annotation, events);
            }
        }

        /** The classes, enum constants and annotations a class sets on an annotation, nested annotations included. */
        private void checkMembers(JavaClass type, String where, JavaAnnotation<?> annotation, ConditionEvents events) {
            for (String property : annotation.getProperties().keySet()) {
                if (!annotation.hasExplicitlyDeclaredProperty(property)) {
                    continue;
                }
                Object value = annotation.getExplicitlyDeclaredProperty(property);
                for (Object element : value instanceof Object[] array ? List.of(array) : List.of(value)) {
                    JavaClass named = element instanceof JavaClass javaClass ? javaClass
                            : element instanceof JavaEnumConstant constant ? constant.getDeclaringClass()
                            : element instanceof JavaAnnotation<?> nested ? nested.getRawType() : null;
                    if (named != null && refused(named)) {
                        events.add(SimpleConditionEvent.violated(type, where + " names <" + named.getName() + "> in @"
                                + annotation.getRawType().getSimpleName() + "(" + property + ")"));
                    }
                    if (element instanceof JavaAnnotation<?> nested) {
                        checkMembers(type, where, nested, events);
                    }
                }
            }
        }

        /** ArchUnit puts the primitive types in {@code java.lang}, so they pass with the JDK. */
        private boolean refused(JavaClass target) {
            JavaClass base = target.getBaseComponentType();
            String packageName = base.getPackageName();
            return !within(packageName, "java") && !within(packageName, "io.runtime.sdk")
                    && !module.contains(base.getName());
        }
    }
}
