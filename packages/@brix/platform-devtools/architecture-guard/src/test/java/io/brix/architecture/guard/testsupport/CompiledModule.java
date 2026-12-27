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
package io.brix.architecture.guard.testsupport;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

/**
 * Compiles the classes of a module that uses a library type, against a stand-in of that type, and imports only the
 * module's own classes: as a module's architecture test does.
 *
 * <p>The stand-in is generated under the library's real class name. A rule whose package pattern names a package the
 * library does not have therefore lets the module through, and its test fails.</p>
 */
public final class CompiledModule {

    private static final int JAVA_17 = 61;

    private static final int UTF8 = 1;

    private static final int CLASS = 7;

    private static final int PUBLIC = 0x0001;

    private static final int SUPER = 0x0020;

    private static final int METHODREF = 10;

    private static final int NAME_AND_TYPE = 12;

    private static final int ACONST_NULL = 0x01;

    private static final int POP = 0x57;

    private static final int POP2 = 0x58;

    private static final int INVOKEVIRTUAL = 0xb6;

    private static final int INVOKESTATIC = 0xb8;

    private static final int RETURN = 0xb1;

    private CompiledModule() {
    }

    /**
     * A module of one class that uses a library class.
     *
     * @param directory an empty directory for the sources and classes
     * @param moduleClass the module class's full name
     * @param libraryClass the library class's full, real name
     * @return the module's classes
     */
    public static JavaClasses using(Path directory, String moduleClass, String libraryClass) {
        return compile(directory, moduleClass,
            new Source(libraryClass, "package %s;%npublic class %s {%n}%n"
                .formatted(packageOf(libraryClass), simpleNameOf(libraryClass))),
            new Source(moduleClass, "package %s;%npublic class %s {%n    public Object used = new %s();%n}%n"
                .formatted(packageOf(moduleClass), simpleNameOf(moduleClass), libraryClass)));
    }

    /**
     * A module of one class that carries an annotation of a library.
     *
     * @param directory an empty directory for the sources and classes
     * @param moduleClass the module class's full name
     * @param annotation the annotation's full, real name
     * @return the module's classes
     */
    public static JavaClasses annotatedWith(Path directory, String moduleClass, String annotation) {
        return compile(directory, moduleClass, annotation(annotation),
            new Source(moduleClass, "package %s;%n@%s%npublic class %s {%n}%n"
                .formatted(packageOf(moduleClass), annotation, simpleNameOf(moduleClass))));
    }

    /**
     * A module of one class that carries an annotation of a library and uses a class of another.
     *
     * @param directory an empty directory for the sources and classes
     * @param moduleClass the module class's full name
     * @param annotation the annotation's full, real name
     * @param libraryClass the used class's full, real name
     * @return the module's classes
     */
    public static JavaClasses annotatedAndUsing(Path directory, String moduleClass, String annotation,
            String libraryClass) {
        return compile(directory, moduleClass, annotation(annotation),
            new Source(libraryClass, "package %s;%npublic class %s {%n}%n"
                .formatted(packageOf(libraryClass), simpleNameOf(libraryClass))),
            new Source(moduleClass, "package %s;%n@%s%npublic class %s {%n    public Object used = new %s();%n}%n"
                .formatted(packageOf(moduleClass), annotation, simpleNameOf(moduleClass), libraryClass)));
    }

    /**
     * A module of one class with a method that carries an annotation of a library.
     *
     * @param directory an empty directory for the sources and classes
     * @param moduleClass the module class's full name
     * @param annotation the annotation's full, real name
     * @return the module's classes
     */
    public static JavaClasses withMethodAnnotatedWith(Path directory, String moduleClass, String annotation) {
        return compile(directory, moduleClass, annotation(annotation),
            new Source(moduleClass, "package %s;%npublic class %s {%n    @%s%n    public void run() {%n    }%n}%n"
                .formatted(packageOf(moduleClass), simpleNameOf(moduleClass), annotation)));
    }

    /**
     * A module of one class with a Spring {@code @Bean} method that takes a library's type, which the container injects.
     *
     * @param directory an empty directory for the sources and classes
     * @param moduleClass the module class's full name
     * @param injected the library type's full, real name
     * @param lazily whether the method takes an {@code ObjectProvider} of the type instead of the type itself
     * @return the module's classes
     */
    public static JavaClasses withBeanTaking(Path directory, String moduleClass, String injected, boolean lazily) {
        String provider = "org.springframework.beans.factory.ObjectProvider";
        String bean = "org.springframework.context.annotation.Bean";
        return compile(directory, moduleClass, annotation(bean),
            new Source(provider, "package %s;%npublic interface ObjectProvider<T> {%n}%n".formatted(packageOf(provider))),
            new Source(injected, "package %s;%npublic interface %s {%n}%n"
                .formatted(packageOf(injected), simpleNameOf(injected))),
            new Source(moduleClass, ("package %s;%npublic class %s {%n    @%s%n    public Object made(%s from) {%n"
                + "        return \"made\";%n    }%n}%n").formatted(packageOf(moduleClass), simpleNameOf(moduleClass), bean,
                lazily ? provider + "<" + injected + ">" : injected)));
    }

    /**
     * A module of one class that calls a method of a library class, with a string argument.
     *
     * @param directory an empty directory for the sources and classes
     * @param moduleClass the module class's full name
     * @param ownerClass the library class's full, real name
     * @param method the method's real name
     * @return the module's classes
     */
    public static JavaClasses calling(Path directory, String moduleClass, String ownerClass, String method) {
        return compile(directory, moduleClass, owner(ownerClass, method),
            new Source(moduleClass, "package %s;%npublic class %s {%n    public Object used = new %s().%s(\"x\");%n}%n"
                .formatted(packageOf(moduleClass), simpleNameOf(moduleClass), ownerClass, method)));
    }

    /**
     * A module of one class that holds a method reference to a method of a library class.
     *
     * @param directory an empty directory for the sources and classes
     * @param moduleClass the module class's full name
     * @param ownerClass the library class's full, real name
     * @param method the method's real name
     * @return the module's classes
     */
    public static JavaClasses referencing(Path directory, String moduleClass, String ownerClass, String method) {
        return compile(directory, moduleClass, owner(ownerClass, method),
            new Source(moduleClass, ("package %s;%npublic class %s {%n"
                + "    public java.util.function.Function<String, Object> used = new %s()::%s;%n}%n")
                .formatted(packageOf(moduleClass), simpleNameOf(moduleClass), ownerClass, method)));
    }

    /**
     * A module of one class with a field of the given type, written as a class file instead of compiled: for a type the
     * compiler cannot reach, such as one of a later JDK or of a package its module does not export. The class file has
     * the constant pool, the class and the field, nothing else.
     *
     * @param directory an empty directory for the class
     * @param moduleClass the module class's full name
     * @param fieldType the field type's full, real name
     * @return the module's classes
     */
    public static JavaClasses withFieldOf(Path directory, String moduleClass, String fieldType) {
        Path file = directory.resolve("classes").resolve(moduleClass.replace('.', '/') + ".class");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(0xCAFEBABE);
            out.writeShort(0);
            out.writeShort(JAVA_17);
            out.writeShort(7);
            out.writeByte(UTF8);
            out.writeUTF(moduleClass.replace('.', '/'));
            out.writeByte(CLASS);
            out.writeShort(1);
            out.writeByte(UTF8);
            out.writeUTF("java/lang/Object");
            out.writeByte(CLASS);
            out.writeShort(3);
            out.writeByte(UTF8);
            out.writeUTF("held");
            out.writeByte(UTF8);
            out.writeUTF("L" + fieldType.replace('.', '/') + ";");
            out.writeShort(PUBLIC | SUPER);
            out.writeShort(2);
            out.writeShort(4);
            out.writeShort(0);
            out.writeShort(1);
            out.writeShort(PUBLIC);
            out.writeShort(5);
            out.writeShort(6);
            out.writeShort(0);
            out.writeShort(0);
            out.writeShort(0);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        return importClassFile(file, bytes.toByteArray());
    }

    /**
     * A module of one class whose method {@code run} calls a method of a class, written as a class file instead of
     * compiled: for a member of a later JDK. The method pushes {@code null} for the receiver and for each argument and
     * drops what the call returns; nothing runs it. The class file has the constant pool, the class and that method,
     * nothing else.
     *
     * @param directory an empty directory for the class
     * @param moduleClass the module class's full name
     * @param ownerClass the full, real name of the class that declares the method, not an interface
     * @param method the method's real name
     * @param descriptor the method's descriptor, such as {@code ()Ljava/lang/Thread$Builder$OfVirtual;}; its
     *     parameters are objects or arrays
     * @param isStatic whether the method is static
     * @return the module's classes
     */
    public static JavaClasses callingInClassFile(Path directory, String moduleClass, String ownerClass, String method,
            String descriptor, boolean isStatic) {
        int arguments = referenceParameters(descriptor) + (isStatic ? 0 : 1);
        char returned = descriptor.charAt(descriptor.indexOf(')') + 1);
        ByteArrayOutputStream code = new ByteArrayOutputStream();
        for (int argument = 0; argument < arguments; argument++) {
            code.write(ACONST_NULL);
        }
        code.write(isStatic ? INVOKESTATIC : INVOKEVIRTUAL);
        code.write(0);
        code.write(10);
        if (returned == 'J' || returned == 'D') {
            code.write(POP2);
        } else if (returned != 'V') {
            code.write(POP);
        }
        code.write(RETURN);
        Path file = directory.resolve("classes").resolve(moduleClass.replace('.', '/') + ".class");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(0xCAFEBABE);
            out.writeShort(0);
            out.writeShort(JAVA_17);
            out.writeShort(14);
            out.writeByte(UTF8);
            out.writeUTF(moduleClass.replace('.', '/'));
            out.writeByte(CLASS);
            out.writeShort(1);
            out.writeByte(UTF8);
            out.writeUTF("java/lang/Object");
            out.writeByte(CLASS);
            out.writeShort(3);
            out.writeByte(UTF8);
            out.writeUTF(ownerClass.replace('.', '/'));
            out.writeByte(CLASS);
            out.writeShort(5);
            out.writeByte(UTF8);
            out.writeUTF(method);
            out.writeByte(UTF8);
            out.writeUTF(descriptor);
            out.writeByte(NAME_AND_TYPE);
            out.writeShort(7);
            out.writeShort(8);
            out.writeByte(METHODREF);
            out.writeShort(6);
            out.writeShort(9);
            out.writeByte(UTF8);
            out.writeUTF("run");
            out.writeByte(UTF8);
            out.writeUTF("()V");
            out.writeByte(UTF8);
            out.writeUTF("Code");
            out.writeShort(PUBLIC | SUPER);
            out.writeShort(2);
            out.writeShort(4);
            out.writeShort(0);
            out.writeShort(0);
            out.writeShort(1);
            out.writeShort(PUBLIC);
            out.writeShort(11);
            out.writeShort(12);
            out.writeShort(1);
            out.writeShort(13);
            out.writeInt(12 + code.size());
            out.writeShort(Math.max(arguments, 2));
            out.writeShort(1);
            out.writeInt(code.size());
            code.writeTo(out);
            out.writeShort(0);
            out.writeShort(0);
            out.writeShort(0);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        return importClassFile(file, bytes.toByteArray());
    }

    private static int referenceParameters(String descriptor) {
        String parameters = descriptor.substring(1, descriptor.indexOf(')'));
        int count = 0;
        int index = 0;
        while (index < parameters.length()) {
            while (parameters.charAt(index) == '[') {
                index++;
            }
            if (parameters.charAt(index) != 'L') {
                assertTrue(index > 0 && parameters.charAt(index - 1) == '[', "a parameter of a primitive type in "
                    + descriptor);
                index++;
            } else {
                index = parameters.indexOf(';', index) + 1;
            }
            count++;
        }
        return count;
    }

    private static JavaClasses importClassFile(Path file, byte[] bytes) {
        try {
            Files.createDirectories(file.getParent());
            Files.write(file, bytes);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        return new ClassFileImporter().importPath(file);
    }

    private static Source annotation(String annotation) {
        return new Source(annotation, ("package %s;%nimport java.lang.annotation.Retention;%n"
            + "import java.lang.annotation.RetentionPolicy;%n@Retention(RetentionPolicy.RUNTIME)%n"
            + "public @interface %s {%n}%n").formatted(packageOf(annotation), simpleNameOf(annotation)));
    }

    private static Source owner(String ownerClass, String method) {
        return new Source(ownerClass, ("package %s;%npublic class %s {%n    public Object %s(String name) {%n"
            + "        return name;%n    }%n}%n").formatted(packageOf(ownerClass), simpleNameOf(ownerClass), method));
    }

    private static JavaClasses compile(Path directory, String moduleClass, Source... sources) {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "the guard's tests need a JDK, not only a JRE");
        Path classes = directory.resolve("classes");
        List<String> arguments = new ArrayList<>(List.of("-d", classes.toString(), "-proc:none"));
        try {
            Files.createDirectories(classes);
            for (Source source : sources) {
                Path file = directory.resolve("sources").resolve(source.className().replace('.', '/') + ".java");
                Files.createDirectories(file.getParent());
                arguments.add(Files.writeString(file, source.code()).toString());
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        ByteArrayOutputStream messages = new ByteArrayOutputStream();
        int result = compiler.run(null, messages, messages, arguments.toArray(String[]::new));
        assertTrue(result == 0, messages::toString);
        return new ClassFileImporter().importPath(classes.resolve(moduleClass.replace('.', '/') + ".class"));
    }

    private static String packageOf(String className) {
        return className.substring(0, className.lastIndexOf('.'));
    }

    private static String simpleNameOf(String className) {
        return className.substring(className.lastIndexOf('.') + 1);
    }

    private record Source(String className, String code) {
    }
}
