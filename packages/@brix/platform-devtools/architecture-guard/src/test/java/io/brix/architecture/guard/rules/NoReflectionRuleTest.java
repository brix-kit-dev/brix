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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import io.brix.architecture.guard.testsupport.CompiledModule;
import io.brix.samples.fixturereflection.core.UsesTypeTokens;
import java.beans.IntrospectionException;
import java.beans.Introspector;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.SerializedLambda;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureClassLoader;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Proves that the reflection rule refuses each way a plugin could reach code it was not handed, by the names the JDK
 * really has, and lets a class through that uses {@code Class} only as a type token. The libraries' helpers are
 * proved in {@code PluginProfileLibrariesTest}. A JDK type the tests cannot compile against on every JDK they run on,
 * a package of a later release or one the JDK does not export, is held in a class file written for the test.
 */
class NoReflectionRuleTest {

    private static final String MODULE_CLASS = "io.brix.samples.fixturereflection.server.HoldsField";

    @Test
    @DisplayName("Loading a class by its name fails, called or referenced")
    void forNameFails() {
        assertRejects(LoadsClassByName.class, "calls method <java.lang.Class.forName(java.lang.String)>");
        assertRejects(ReferencesForName.class, "references method <java.lang.Class.forName(java.lang.String)>");
    }

    @Test
    @DisplayName("Looking up a method and invoking it fails")
    void invokingAMethodFails() {
        assertRejects(InvokesMethod.class, "calls method <java.lang.Class.getMethod(",
            "calls method <java.lang.reflect.Method.invoke(");
    }

    @Test
    @DisplayName("Opening a private field fails")
    void openingAFieldFails() {
        assertRejects(OpensField.class, "calls method <java.lang.Class.getDeclaredField(",
            "calls method <java.lang.reflect.Field.setAccessible(boolean)>");
    }

    @Test
    @DisplayName("Building an instance through its constructor object fails")
    void constructorObjectFails() {
        assertRejects(CreatesInstance.class, "calls method <java.lang.Class.getDeclaredConstructor(",
            "calls method <java.lang.reflect.Constructor.newInstance(");
    }

    @Test
    @DisplayName("A dynamic proxy fails")
    void proxyFails() {
        assertRejects(MakesProxy.class, "calls method <java.lang.reflect.Proxy.newProxyInstance(");
    }

    @Test
    @DisplayName("A method handle fails (java.lang.invoke)")
    void methodHandleFails() {
        assertRejects(FindsMethodHandle.class, "calls method <java.lang.invoke.MethodHandles.lookup()>");
    }

    @Test
    @DisplayName("Introspecting a bean fails (java.beans)")
    void beanIntrospectionFails() {
        assertRejects(IntrospectsBean.class, "calls method <java.beans.Introspector.getBeanInfo(java.lang.Class)>");
    }

    @Test
    @DisplayName("Reading an annotation of a class at run time fails: Class is a type token only")
    void readingAnnotationsFails() {
        assertRejects(ReadsAnnotation.class, "calls method <java.lang.Class.getAnnotation(java.lang.Class)>");
    }

    @Test
    @DisplayName("Listing packages fails (Package), and so does an array of them, by its component type")
    void packagesFail() {
        assertRejects(ReadsPackages.class, "calls method <java.lang.Package.getPackages()>",
            "depends on component type <java.lang.Package>");
    }

    @Test
    @DisplayName("Taking a class's class loader fails")
    void classLoaderOfAClassFails() {
        assertRejects(TakesClassLoader.class, "calls method <java.lang.Class.getClassLoader()>");
    }

    @Test
    @DisplayName("Loading a class through the system class loader fails")
    void systemClassLoaderFails() {
        assertRejects(LoadsThroughSystemLoader.class,
            "calls method <java.lang.ClassLoader.loadClass(java.lang.String)>");
    }

    @Test
    @DisplayName("Creating a class loader fails, and so does being one: a class assignable to ClassLoader")
    void classLoadersFail() {
        assertRejects(CreatesClassLoader.class, "calls constructor <java.net.URLClassLoader.<init>(");
        assertRejects(IsClassLoader.class, "extends class <java.security.SecureClassLoader>");
    }

    @Test
    @DisplayName("Taking or replacing the thread's context class loader fails")
    void contextClassLoaderFails() {
        assertRejects(UsesContextClassLoader.class, "calls method <java.lang.Thread.getContextClassLoader()>",
            "calls method <java.lang.Thread.setContextClassLoader(java.lang.ClassLoader)>");
    }

    @Test
    @DisplayName("Loading services fails, the nested provider type too")
    void serviceLoaderFails() {
        assertRejects(LoadsServices.class, "calls method <java.util.ServiceLoader.load(java.lang.Class)>",
            "<java.util.ServiceLoader$Provider.type()>");
    }

    @Test
    @DisplayName("Reaching a module or the boot layer fails")
    void modulesFail() {
        assertRejects(ReachesModules.class, "calls method <java.lang.Class.getModule()>",
            "calls method <java.lang.Module.getName()>", "calls method <java.lang.ModuleLayer.boot()>");
    }

    @Test
    @DisplayName("Holding the JVM's instrumentation fails (java.lang.instrument)")
    void instrumentationFails() {
        assertRejects(HoldsInstrumentation.class, "has type <java.lang.instrument.Instrumentation>");
    }

    @Test
    @DisplayName("Loading native code fails, through System and through Runtime")
    void nativeCodeFails() {
        assertRejects(LoadsNativeCode.class, "calls method <java.lang.System.loadLibrary(java.lang.String)>",
            "calls method <java.lang.System.load(java.lang.String)>",
            "calls method <java.lang.Runtime.loadLibrary(java.lang.String)>",
            "calls method <java.lang.Runtime.load(java.lang.String)>");
    }

    @Test
    @DisplayName("The JDK's internals fail: sun.misc and sun.reflect")
    void unsupportedInternalsFail() {
        assertRejects(ReachesUnsafe.class, "references class object <sun.misc.Unsafe>");
        assertRejects(ReachesReflectionFactory.class,
            "calls method <sun.reflect.ReflectionFactory.getReflectionFactory()>");
    }

    @Test
    @DisplayName("A type of java.lang.foreign or jdk.internal fails, by its real name")
    void foreignAndInternalTypesFail(@TempDir Path directory) throws Exception {
        for (String type : new String[] {"java.lang.foreign.Arena", "jdk.internal.misc.Unsafe"}) {
            JavaClasses module = CompiledModule.withFieldOf(Files.createTempDirectory(directory, "module"),
                MODULE_CLASS, type);

            AssertionError error = assertThrows(AssertionError.class, () -> NoReflectionRule.rule().check(module),
                type);
            assertTrue(error.getMessage().contains(MODULE_CLASS), error.getMessage());
            assertTrue(error.getMessage().contains("has type <" + type + ">"), error.getMessage());
        }
    }

    @Test
    @DisplayName("A class that uses Class only as a type token passes, with javac's SerializedLambda, records, an enum "
        + "switch and assert")
    void typeTokensPass() {
        JavaClasses classes = new ClassFileImporter().importPackages("io.brix.samples.fixturereflection.core");

        assertTrue(classes.get(UsesTypeTokens.class).tryGetMethod("$deserializeLambda$", SerializedLambda.class)
            .isPresent(), "the fixture has a serializable lambda");
        assertTrue(classes.size() > 6, "the fixture's records, enum and switch map are imported: " + classes.size());
        Set<String> members = new TreeSet<>();
        for (JavaClass type : classes) {
            Stream.concat(type.getMethodCallsFromSelf().stream(), type.getMethodReferencesFromSelf().stream())
                .filter(access -> access.getTargetOwner().getName().equals("java.lang.Class"))
                .forEach(access -> members.add(access.getName()));
        }
        assertEquals(new TreeSet<>(NoReflectionRule.TYPE_TOKEN), members, "the fixture uses every type token member");
        assertDoesNotThrow(() -> NoReflectionRule.rule().check(classes));
    }

    @Test
    @DisplayName("The rule says why and what to use instead")
    void failureNamesTheRootClauseAndTheWayInstead() {
        AssertionError error = assertThrows(AssertionError.class,
            () -> NoReflectionRule.rule().check(new ClassFileImporter().importClasses(LoadsClassByName.class)));

        assertTrue(error.getMessage().contains("root A-2, BRX-RS-ERROR-005, MANIFEST-016, MANIFEST-019"),
            error.getMessage());
        assertTrue(error.getMessage().contains("PluginContext.require() or find()"), error.getMessage());
        assertTrue(error.getMessage().contains("Class.getResourceAsStream"), error.getMessage());
    }

    private static void assertRejects(Class<?> violating, String... refused) {
        JavaClasses classes = new ClassFileImporter().importClasses(violating);

        AssertionError error = assertThrows(AssertionError.class, () -> NoReflectionRule.rule().check(classes),
            violating.getName());
        assertTrue(error.getMessage().contains(violating.getName()), error.getMessage());
        for (String text : refused) {
            assertTrue(error.getMessage().contains(text), text + " in " + error.getMessage());
        }
    }

    /** Loads a class by its name: forbidden. */
    private static final class LoadsClassByName {

        Object load(String name) throws ClassNotFoundException {
            return Class.forName(name);
        }
    }

    /** Holds {@code Class.forName} as a method reference: forbidden. */
    private static final class ReferencesForName {

        interface Loader {

            Class<?> load(String name) throws ClassNotFoundException;
        }

        Loader loader() {
            return Class::forName;
        }
    }

    /** Looks up a method and invokes it: forbidden. */
    private static final class InvokesMethod {

        Object call(Object target) throws ReflectiveOperationException {
            return target.getClass().getMethod("toString").invoke(target);
        }
    }

    /** Opens a private field: forbidden. */
    private static final class OpensField {

        Object read(Object target) throws ReflectiveOperationException {
            Field field = target.getClass().getDeclaredField("secret");
            field.setAccessible(true);
            return field.get(target);
        }
    }

    /** Builds an instance through its constructor object: forbidden. */
    private static final class CreatesInstance {

        Object create(Class<?> type) throws ReflectiveOperationException {
            return type.getDeclaredConstructor().newInstance();
        }
    }

    /** Makes a dynamic proxy: forbidden. */
    private static final class MakesProxy {

        Object proxy() {
            return Proxy.newProxyInstance(Runnable.class.getClassLoader(), new Class<?>[] {Runnable.class},
                (proxy, method, arguments) -> null);
        }
    }

    /** Looks up a method handle: forbidden. */
    private static final class FindsMethodHandle {

        Object find() throws ReflectiveOperationException {
            return MethodHandles.lookup().findStatic(System.class, "getenv",
                MethodType.methodType(String.class, String.class));
        }
    }

    /** Introspects a bean: forbidden. */
    private static final class IntrospectsBean {

        Object describe(Class<?> type) throws IntrospectionException {
            return Introspector.getBeanInfo(type);
        }
    }

    /** Reads an annotation of a class at run time: forbidden. */
    private static final class ReadsAnnotation {

        boolean deprecated(Class<?> type) {
            return type.getAnnotation(Deprecated.class) != null;
        }
    }

    /** Lists the packages of its class loader and hands them out: forbidden. */
    private static final class ReadsPackages {

        Package[] all() {
            return Package.getPackages();
        }
    }

    /** Takes its class loader: forbidden. */
    private static final class TakesClassLoader {

        Object loader() {
            return getClass().getClassLoader();
        }
    }

    /** Loads a class through the system class loader: forbidden. */
    private static final class LoadsThroughSystemLoader {

        Object load(String name) throws ClassNotFoundException {
            return ClassLoader.getSystemClassLoader().loadClass(name);
        }
    }

    /** Creates a class loader of its own: forbidden. */
    private static final class CreatesClassLoader {

        Object create() {
            return new URLClassLoader(new URL[0]);
        }
    }

    /** Is a class loader: forbidden. */
    private static final class IsClassLoader extends SecureClassLoader {
    }

    /** Takes and replaces the thread's context class loader: forbidden. */
    private static final class UsesContextClassLoader {

        Object swap(Thread thread) {
            Object previous = thread.getContextClassLoader();
            thread.setContextClassLoader(null);
            return previous;
        }
    }

    /** Loads services from the class path and names their types: forbidden. */
    private static final class LoadsServices {

        Object types() {
            return ServiceLoader.load(Runnable.class).stream().map(ServiceLoader.Provider::type).toList();
        }
    }

    /** Reaches its module and the boot layer: forbidden. */
    private static final class ReachesModules {

        Object module() {
            return getClass().getModule().getName();
        }

        Object layer() {
            return ModuleLayer.boot();
        }
    }

    /** Holds the JVM's instrumentation: forbidden. */
    private static final class HoldsInstrumentation {

        private java.lang.instrument.Instrumentation instrumentation;

        Object held() {
            return instrumentation;
        }
    }

    /** Loads native code: forbidden. */
    private static final class LoadsNativeCode {

        void load() {
            System.loadLibrary("sqlite");
            System.load("/opt/lib/libsqlite.so");
            Runtime.getRuntime().loadLibrary("sqlite");
            Runtime.getRuntime().load("/opt/lib/libsqlite.so");
        }
    }

    /** Reaches the JDK's {@code Unsafe}: forbidden. */
    private static final class ReachesUnsafe {

        Object type() {
            return sun.misc.Unsafe.class;
        }
    }

    /** Reaches the JDK's reflection factory: forbidden. */
    private static final class ReachesReflectionFactory {

        Object factory() {
            return sun.reflect.ReflectionFactory.getReflectionFactory();
        }
    }
}
