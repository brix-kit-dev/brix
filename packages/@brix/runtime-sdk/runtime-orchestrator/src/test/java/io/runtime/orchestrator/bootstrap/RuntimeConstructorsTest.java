/*
 * Copyright 2026 Runtime SDK Authors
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
package io.runtime.orchestrator.bootstrap;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaConstructor;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

/**
 * The runtime itself uses every constructor of its classes (convergence list 45x-6 and 45x-7). One that only tests call
 * builds a host nobody runs: without the owners' units of work, the grants or the providers' access policies.
 */
class RuntimeConstructorsTest {

    @Test
    void theRuntimeUsesEachConstructorOfAClassWithSeveral() {
        JavaClasses runtime = new ClassFileImporter().withImportOption(new ImportOption.DoNotIncludeTests())
            .importPackages("io.runtime.orchestrator");

        List<String> onlyTests = runtime.stream()
            .filter(type -> !type.isRecord())
            .flatMap(type -> unused(type).stream()).map(JavaConstructor::getFullName).sorted().toList();

        assertEquals(List.of(), onlyTests);
    }

    /** The constructors of a class with several that no code of the runtime reaches, not through another one either. */
    private static Set<JavaConstructor> unused(JavaClass type) {
        Set<JavaConstructor> unused = new HashSet<>(type.getConstructors());
        unused.removeIf(constructor -> constructor.getModifiers().contains(JavaModifier.PRIVATE));
        if (unused.size() < 2) {
            return Set.of();
        }
        while (unused.removeIf(constructor -> constructor.getAccessesToSelf().stream()
                .anyMatch(call -> !unused.contains(call.getOrigin())))) {
            // One constructor less may leave another one reached.
        }
        return unused;
    }
}
