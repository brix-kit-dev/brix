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

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.lang.AbstractClassesTransformer;
import com.tngtech.archunit.lang.ClassesTransformer;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLConnection;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Where a module's classes and resources are: its {@code target/classes}, or the JAR the classes come from.
 *
 * @param root the URI its resource names are appended to, such as {@code jar:file:/repo/plugin.jar!/}
 */
record ModuleArtifact(String root) {

    /** The artifacts of the checked classes that the filter takes. */
    static ClassesTransformer<ModuleArtifact> artifactsOf(Predicate<JavaClass> filter) {
        return new AbstractClassesTransformer<>("artifacts") {
            @Override
            public Iterable<ModuleArtifact> doTransform(JavaClasses classes) {
                Set<ModuleArtifact> artifacts = new LinkedHashSet<>();
                for (JavaClass type : classes) {
                    if (filter.test(type)) {
                        type.getSource().ifPresent(source -> artifacts.add(of(type, source.getUri())));
                    }
                }
                return artifacts;
            }
        };
    }

    private static ModuleArtifact of(JavaClass type, URI classFile) {
        String root = classFile.toString();
        for (int segment = type.getName().split("\\.").length; segment > 0; segment--) {
            root = root.substring(0, root.lastIndexOf('/'));
        }
        return new ModuleArtifact(root + '/');
    }

    boolean holds(String resource) {
        try {
            URLConnection connection = URI.create(root + resource).toURL().openConnection();
            connection.setUseCaches(false);
            try (InputStream content = connection.getInputStream()) {
                return content != null;
            }
        } catch (FileNotFoundException absent) {
            return false;
        } catch (IOException unreadable) {
            throw new UncheckedIOException("cannot read " + root + resource, unreadable);
        }
    }
}
