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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchRule;
import io.brix.platform.fixture.CompliantPlatformService;
import io.brix.samples.fixturealpha.core.AlphaPrice;
import io.brix.samples.fixturepersistence.core.UsesPersistenceCapability;
import io.brix.samples.fixturepersistence.server.CatchesDaoException;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Proves that the persistence rules (root A-13, BRX-RS-DATA-025) check every class of a module, whatever its package: a
 * platform plugin's service class and a business plugin's server class that reach the database themselves fail, each
 * rule naming its own part only; a class that reaches its data through {@code PersistenceCapability} passes; a module
 * without classes fails.
 */
class PersistenceBoundaryRuleTest {

    private static final List<Class<?>> VIOLATING = List.of(
        io.brix.platform.fixturepersistence.service.ReachesDataItself.class,
        io.brix.samples.fixturepersistence.server.ReachesDataItself.class);

    /**
     * The JDBC types the fixtures depend on, as a violation names its target ({@code <type>}): a method's signature
     * names {@code javax.sql.DataSource} too, so the bare name would not show which dependency was refused.
     */
    private static final List<String> JDBC = List.of("<java.sql.Connection>", "<java.sql.SQLException>",
        "<javax.sql.DataSource", "<org.springframework.jdbc.core.JdbcTemplate>");

    /** The migration engine's type and the deprecated capability, as a violation names them. */
    private static final List<String> OTHER_DATA_ACCESS = List.of("<org.flywaydb.core.Flyway>",
        "<" + PersistenceBoundaryRule.DATABASE_CAPABILITY);

    @Test
    @DisplayName("A plugin class that uses JDBC fails, the JDK's and Spring's, and the rule names nothing else")
    void jdbcFails() {
        for (Class<?> violating : VIOLATING) {
            String message = failureOf(PersistenceBoundaryRule.noJdbcApi(), violating);

            JDBC.forEach(type -> assertTrue(message.contains(type), type + " in " + message));
            OTHER_DATA_ACCESS.forEach(type -> assertFalse(message.contains(type), type + " in " + message));
        }
    }

    @Test
    @DisplayName("A plugin class that uses a migration engine or DatabaseCapability fails, and the rule names no JDBC")
    void otherDataAccessFails() {
        for (Class<?> violating : VIOLATING) {
            String message = failureOf(PersistenceBoundaryRule.noOtherDataAccessApi(), violating);

            OTHER_DATA_ACCESS.forEach(type -> assertTrue(message.contains(type), type + " in " + message));
            JDBC.forEach(type -> assertFalse(message.contains(type), type + " in " + message));
        }
    }

    @Test
    @DisplayName("A plugin class that only catches a Spring DAO exception fails: it judges a database exception type")
    void caughtDaoExceptionFails() {
        String message = failureOf(PersistenceBoundaryRule.noOtherDataAccessApi(), CatchesDaoException.class);

        assertTrue(message.contains("<org.springframework.dao.DataIntegrityViolationException>"), message);
        assertTrue(message.contains(CatchesDaoException.class.getName() + ".save("), message);
    }

    @Test
    @DisplayName("A plugin class that takes its repository from PersistenceCapability inside the unit of work passes")
    void persistenceCapabilityPasses() {
        JavaClasses classes = importing(UsesPersistenceCapability.class, CompliantPlatformService.class, AlphaPrice.class);

        for (ArchRule rule : rules()) {
            assertDoesNotThrow(() -> rule.check(classes), rule.getDescription());
        }
    }

    @Test
    @DisplayName("A module without classes fails every rule rather than passing on nothing")
    void noClassFails(@TempDir Path empty) {
        JavaClasses none = new ClassFileImporter().importPath(empty);

        for (ArchRule rule : rules()) {
            assertThrows(AssertionError.class, () -> rule.check(none), rule.getDescription());
        }
    }

    private static List<ArchRule> rules() {
        return List.of(PersistenceBoundaryRule.noJdbcApi(), PersistenceBoundaryRule.noOtherDataAccessApi());
    }

    private static String failureOf(ArchRule rule, Class<?> violating) {
        AssertionError error = assertThrows(AssertionError.class, () -> rule.check(importing(violating)),
            violating.getName());
        assertTrue(error.getMessage().contains(violating.getName()), error.getMessage());
        return error.getMessage();
    }

    private static JavaClasses importing(Class<?>... classes) {
        return new ClassFileImporter().importClasses(classes);
    }
}
