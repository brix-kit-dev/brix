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

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;

import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaCodeUnitAccess;
import com.tngtech.archunit.core.domain.PackageMatchers;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A plugin uses no reflection (root BRX-RS A-2, ERROR-005, MANIFEST-016, MANIFEST-019): it takes its capabilities from
 * {@code PluginContext.require()} or {@code find()}, reaches other plugins through their generated clients, wires
 * itself in explicit code and reads its own resources with {@code Class.getResourceAsStream}. Reflection would reach
 * what the runtime did not hand it, such as a JDBC driver or the container, past every rule that judges dependencies.
 *
 * <p>The rule refuses, in every class the module's test imports, whatever its package:</p>
 * <ul>
 *   <li>the JDK's reflection API: {@code java.lang.reflect}, {@code java.lang.invoke}, {@code java.beans} and
 *   {@code Package}. javac's {@code SerializedLambda}, which every serializable lambda depends on, passes: it only
 *   describes the lambda;</li>
 *   <li>any member of {@code Class} that does not use it as a type token. The rule lists the ones that do: the names,
 *   {@code isInstance}, {@code cast}, {@code isAssignableFrom}, the kind checks, arrays and enum constants,
 *   {@code getResource} and {@code getResourceAsStream}. A member the JDK adds later is refused until it is
 *   listed;</li>
 *   <li>loading code: {@code ClassLoader} and every class assignable to it, the thread's context class loader,
 *   {@code ServiceLoader}, {@code Module}, {@code ModuleLayer}, {@code java.lang.instrument}, {@code load} and
 *   {@code loadLibrary} of {@code System} and {@code Runtime}, {@code java.lang.foreign};</li>
 *   <li>the JDK's internals: {@code sun.misc}, {@code sun.reflect}, {@code jdk.internal};</li>
 *   <li>the reflection, bytecode and class loading helpers of the libraries a plugin can reach: the packages and types
 *   the rule lists, and Jackson's {@code TypeFactory.findClass} and {@code classForName}. The list is closed: a helper
 *   it does not name passes.</li>
 * </ul>
 *
 * <p>The rule is a static gate (D215): it sees what the bytecode names. Code called by a name held in data, through an
 * expression language, JNDI, JMX, a script engine or Java deserialization, passes it (standard-link plan queue item
 * 33), and an author who means to get around it can. Code that is not trusted runs in a process of its own (root
 * AUTH-001, AUTH-002, S-11). An invokedynamic bootstrap is no dependency, so lambdas, records, string concatenation and
 * pattern switches pass. A nested type counts as its outer type in the lists.</p>
 *
 * @author Brix Architecture Team
 * @since 3.3.0
 */
public final class NoReflectionRule {

    /** javac writes it into {@code $deserializeLambda$} of every class with a serializable lambda. */
    static final String SERIALIZED_LAMBDA = "java.lang.invoke.SerializedLambda";

    /** The JDK's reflection API, its ways to load or link code, and its internals. */
    static final String[] JDK_PACKAGES = {
        "java.lang.reflect..", "java.lang.invoke..", "java.beans..", "java.lang.instrument..", "java.lang.foreign..",
        "sun.misc..", "sun.reflect..", "jdk.internal.."
    };

    /** The JDK types that load code or describe it, besides {@code ClassLoader} and every class assignable to it. */
    static final Set<String> JDK_TYPES = Set.of(
        "java.lang.Module", "java.lang.ModuleLayer", "java.lang.Package", "java.util.ServiceLoader");

    /**
     * The members of {@code Class} that use it as a type token; any other member of {@code Class} is refused. javac
     * writes {@code Object} as the owner of a call to {@code getClass}, {@code hashCode} or {@code equals}, which
     * {@code Class} does not declare, so the rule never sees them as members of {@code Class}.
     */
    static final Set<String> TYPE_TOKEN = Set.of(
        "getName", "getSimpleName", "getCanonicalName", "getTypeName", "getPackageName", "toString",
        "describeConstable", "descriptorString",
        "isInstance", "cast", "isAssignableFrom", "isInterface", "isArray", "isPrimitive", "isAnnotation", "isEnum",
        "isRecord", "isSealed", "isHidden", "isSynthetic", "isAnonymousClass", "isLocalClass", "isMemberClass",
        "getComponentType", "componentType", "arrayType", "getEnumConstants",
        "getResource", "getResourceAsStream", "desiredAssertionStatus");

    /** Members of other types that hand out a class loader, load native code or load a class by its name. */
    static final Map<String, Set<String>> REFUSED_MEMBERS = Map.of(
        "java.lang.Thread", Set.of("getContextClassLoader", "setContextClassLoader"),
        "java.lang.System", Set.of("load", "loadLibrary"),
        "java.lang.Runtime", Set.of("load", "loadLibrary"),
        "tools.jackson.databind.type.TypeFactory", Set.of("findClass", "classForName"),
        "com.fasterxml.jackson.databind.type.TypeFactory", Set.of("findClass", "classForName"));

    /**
     * Libraries whose packages reflect, generate or weave bytecode, load classes or scan the class path: Spring's
     * cglib, objenesis, ASM, AOP, instrumentation and class file reading; byte-buddy, ASM, objenesis, cglib, javassist;
     * commons-lang3's reflection, commons-beanutils; Guava's reflection; Reflections and ClassGraph; Jackson's
     * introspection; Kotlin's reflection; AspectJ; the JAXB runtime's accessors.
     */
    static final String[] LIBRARY_PACKAGES = {
        "org.springframework.cglib..", "org.springframework.objenesis..", "org.springframework.asm..",
        "org.springframework.aop..", "org.springframework.instrument..", "org.springframework.core.type.classreading..",
        "net.bytebuddy..", "org.objectweb.asm..", "org.objenesis..", "net.sf.cglib..", "javassist..",
        "org.apache.commons.lang3.reflect..", "org.apache.commons.beanutils..", "org.apache.commons.beanutils2..",
        "com.google.common.reflect..", "org.reflections..", "io.github.classgraph..",
        "tools.jackson.databind.introspect..", "com.fasterxml.jackson.databind.introspect..",
        "kotlin.reflect..", "org.aspectj..", "org.glassfish.jaxb.runtime.v2.runtime.reflect.."
    };

    /** Single types of other libraries whose purpose is reflection or loading a class by its name. */
    static final Set<String> LIBRARY_TYPES = Set.of(
        "org.springframework.util.ReflectionUtils", "org.springframework.util.ClassUtils",
        "org.springframework.util.MethodInvoker", "org.springframework.beans.BeanUtils",
        "org.springframework.beans.BeanWrapper", "org.springframework.beans.BeanWrapperImpl",
        "org.springframework.beans.DirectFieldAccessor", "org.springframework.beans.PropertyAccessorFactory",
        "org.springframework.beans.support.ArgumentConvertingMethodInvoker",
        "org.springframework.core.MethodIntrospector", "org.springframework.core.io.support.SpringFactoriesLoader",
        "org.apache.commons.lang3.ClassUtils", "org.apache.commons.lang3.builder.ReflectionToStringBuilder",
        "org.apache.commons.lang3.builder.ReflectionDiffBuilder", "tools.jackson.databind.util.ClassUtil",
        "com.fasterxml.jackson.databind.util.ClassUtil", "io.swagger.v3.core.util.ReflectionUtils",
        "io.github.resilience4j.core.ClassUtils", "org.mapstruct.factory.Mappers");

    private static final PackageMatchers REFUSED_PACKAGES = PackageMatchers.of(with(JDK_PACKAGES, LIBRARY_PACKAGES));

    private static final String CLASS = "java.lang.Class";

    private static final String CLASS_LOADER = "java.lang.ClassLoader";

    private NoReflectionRule() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Refuses reflection, loading code, the JDK's internals and the libraries' reflection helpers in every class.
     *
     * @return ArchUnit rule instance
     */
    public static ArchRule rule() {
        return classes()
                .should(new UseNoReflection())
                .because("root A-2, BRX-RS-ERROR-005, MANIFEST-016, MANIFEST-019: a plugin takes its "
                        + "capabilities from PluginContext.require() or find(), calls other plugins through their "
                        + "generated clients, wires itself in explicit code and reads its own resources with "
                        + "Class.getResourceAsStream. It does not reflect, load code, reach the JDK's internals or use "
                        + "a library's reflection helpers, and uses a Class only as a type token: its names, "
                        + "isInstance, cast, isAssignableFrom");
    }

    /** Whether a type a plugin depends on is refused: by its package, its or its outer type's name, or as a loader. */
    static boolean refusedType(JavaClass target) {
        String name = target.getName();
        if (name.equals(SERIALIZED_LAMBDA)) {
            return false;
        }
        return REFUSED_PACKAGES.test(target.getPackageName())
                || KnownViolations.listed(name, JDK_TYPES)
                || KnownViolations.listed(name, LIBRARY_TYPES)
                || target.isAssignableTo(CLASS_LOADER);
    }

    /** Whether calling or referencing a member of the given type is refused. */
    static boolean refusedMember(String owner, String member) {
        if (owner.equals(CLASS)) {
            return !TYPE_TOKEN.contains(member);
        }
        return REFUSED_MEMBERS.getOrDefault(owner, Set.of()).contains(member);
    }

    private static String[] with(String[] packages, String... more) {
        String[] all = new String[packages.length + more.length];
        System.arraycopy(packages, 0, all, 0, packages.length);
        System.arraycopy(more, 0, all, packages.length, more.length);
        return all;
    }

    /**
     * A class depends on no refused type, and calls or references no refused member. ArchUnit adds a dependency on an
     * array's component type, so an array of a refused type is refused too. A call creates a dependency on the member's
     * owner only, not on what it returns, so the members of {@code Class}, {@code Thread}, {@code System},
     * {@code Runtime} and Jackson's {@code TypeFactory} are judged by the calls and method references themselves.
     */
    private static final class UseNoReflection extends ArchCondition<JavaClass> {

        UseNoReflection() {
            super("use no reflection, load no code, reach none of the JDK's internals and use no library's reflection "
                    + "helpers");
        }

        @Override
        public void check(JavaClass type, ConditionEvents events) {
            for (Dependency dependency : type.getDirectDependenciesFromSelf()) {
                if (refusedType(dependency.getTargetClass())) {
                    events.add(SimpleConditionEvent.violated(type, dependency.getDescription()));
                }
            }
            List<JavaCodeUnitAccess<?>> accesses = new ArrayList<>(type.getMethodCallsFromSelf());
            accesses.addAll(type.getMethodReferencesFromSelf());
            for (JavaCodeUnitAccess<?> access : accesses) {
                if (refusedMember(access.getTargetOwner().getName(), access.getName())) {
                    events.add(SimpleConditionEvent.violated(type, access.getDescription()));
                }
            }
        }
    }
}
