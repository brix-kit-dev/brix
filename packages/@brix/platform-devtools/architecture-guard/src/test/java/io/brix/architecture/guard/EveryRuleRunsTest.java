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
package io.brix.architecture.guard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * A rule that no profile runs checks no module, however well it is tested, and its reader believes that the guard holds
 * it: a comment in platform-admin's console said so of one (standard-link plan, convergence list, point 45x-2).
 */
class EveryRuleRunsTest {

    @Test
    @DisplayName("A profile runs every rule that the guard offers")
    void aProfileRunsEveryRule() {
        List<JavaMethod> offered = new ClassFileImporter().withImportOption(new ImportOption.DoNotIncludeTests())
            .importPackages("io.brix.architecture.guard").stream()
            .filter(type -> type.getPackageName().startsWith("io.brix.architecture.guard.rules"))
            .flatMap(type -> type.getMethods().stream())
            .filter(method -> method.getRawReturnType().isAssignableTo(ArchRule.class)
                && method.getModifiers().contains(JavaModifier.PUBLIC))
            .toList();
        List<String> unused = offered.stream()
            .filter(method -> method.getCallsOfSelf().stream().noneMatch(call ->
                call.getOriginOwner().getPackageName().equals("io.brix.architecture.guard.profiles")))
            .map(method -> method.getOwner().getSimpleName() + "." + method.getName()).sorted().toList();

        assertFalse(offered.isEmpty());
        assertEquals(List.of(), unused, "rules that no profile runs");
    }
}
