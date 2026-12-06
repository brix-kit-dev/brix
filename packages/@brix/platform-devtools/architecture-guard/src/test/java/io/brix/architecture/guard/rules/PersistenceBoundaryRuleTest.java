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
import io.brix.platform.fixture.redis.UnlistedRedisClient;
import io.brix.platform.fixturepersistence.config.WiresPersistence;
import io.brix.platform.fixturepersistence.containerlisted.ListedPersistenceConfiguration;
import io.brix.platform.fixturepersistence.service.ManagesTransactions;
import io.brix.platform.fixturepersistence.tx.ListedTransactionalService;
import io.brix.platform.fixturepersistence.whitelistlisted.ListedLegacyEntity;
import io.brix.samples.fixturealpha.core.AlphaPrice;
import io.brix.samples.fixturepersistence.core.CheckedInvoice;
import io.brix.samples.fixturepersistence.core.ClearingOrders;
import io.brix.samples.fixturepersistence.core.DdlInMapping;
import io.brix.samples.fixturepersistence.core.DeclaredOrders;
import io.brix.samples.fixturepersistence.core.DottedTableName;
import io.brix.samples.fixturepersistence.core.EmptyColumnDefinition;
import io.brix.samples.fixturepersistence.core.InBillingSchema;
import io.brix.samples.fixturepersistence.core.InErpCatalog;
import io.brix.samples.fixturepersistence.core.JoinTableInSchema;
import io.brix.samples.fixturepersistence.core.JpqlOrders;
import io.brix.samples.fixturepersistence.core.NamedNativeOrder;
import io.brix.samples.fixturepersistence.core.NativeOrders;
import io.brix.samples.fixturepersistence.core.OutsideWhitelist;
import io.brix.samples.fixturepersistence.core.PlainInvoice;
import io.brix.samples.fixturepersistence.core.RewritesQueries;
import io.brix.samples.fixturepersistence.core.RunsNativeSql;
import io.brix.samples.fixturepersistence.core.SecondaryTableInSchema;
import io.brix.samples.fixturepersistence.core.StereotypedOrders;
import io.brix.samples.fixturepersistence.core.UsesPersistenceCapability;
import io.brix.samples.fixturepersistence.core.VarcharDocument;
import io.brix.samples.fixturepersistence.core.WhitelistedOrder;
import io.brix.samples.fixturepersistence.core.WhitelistedOrders;
import io.brix.samples.fixturepersistence.server.CatchesDaoException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Proves that the persistence rules (root A-13, BRX-RS-DATA-025) check every class of a module, whatever its package: a
 * platform plugin's service class and a business plugin's server class that reach the database themselves fail, each
 * rule naming its own part only; a class that reaches its data through {@code PersistenceCapability} passes, and so does
 * a repository interface the plugin only declares; a module without classes fails.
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
    @DisplayName("A repository with a native query, @NativeQuery, @Procedure or a database function in its JPQL fails")
    void nativeQueriesFail() {
        String message = failureOf(PersistenceBoundaryRule.noNativeSql(), NativeOrders.class);

        for (String method : List.of(".all()", ".nativeAll()", ".archive()", ".locked()", ".page()")) {
            assertTrue(message.contains(NativeOrders.class.getName() + method), method + " in " + message);
        }
        for (String says : List.of("@Query(nativeQuery = true)", "native SQL: @NativeQuery", "native SQL: @Procedure",
                "database function in its JPQL (value): select o from Order o where function('pg_advisory_xact_lock'",
                "database function in its JPQL (countQuery)")) {
            assertTrue(message.contains(says), says + " in " + message);
        }
    }

    @Test
    @DisplayName("A named native query fails, and so does a call that runs native SQL")
    void namedNativeQueryAndNativeCallFail() {
        assertTrue(failureOf(PersistenceBoundaryRule.noNativeSql(), NamedNativeOrder.class)
            .contains("declares native SQL: @NamedNativeQuery"));
        assertTrue(failureOf(PersistenceBoundaryRule.noNativeSql(), RunsNativeSql.class)
            .contains(RunsNativeSql.class.getName() + ".count(jakarta.persistence.EntityManager) runs native SQL: calls "
                + "jakarta.persistence.EntityManager.createNativeQuery"));
    }

    @Test
    @DisplayName("A repository queried in JPQL passes, words that only contain function or sql included")
    void jpqlPasses() {
        assertDoesNotThrow(() -> PersistenceBoundaryRule.noNativeSql().check(importing(JpqlOrders.class)));
    }

    @Test
    @DisplayName("A mapping that names a schema or a catalog fails: on the table, in its name, on a join table, nested")
    void hardcodedSchemaFails() {
        Map<Class<?>, String> cases = Map.of(
            InBillingSchema.class, "names schema 'billing' in @Table",
            InErpCatalog.class, "names catalog 'erp' in @Table",
            DottedTableName.class, "names table 'billing.invoice' with a schema in @Table",
            JoinTableInSchema.class, JoinTableInSchema.class.getName() + ".lines names schema 'billing' in @JoinTable",
            SecondaryTableInSchema.class, "names schema 'billing' in @SecondaryTable");

        cases.forEach((fixture, says) -> {
            String message = failureOf(PersistenceBoundaryRule.noHardcodedSchema(), fixture);
            assertTrue(message.contains(says), says + " in " + message);
        });
    }

    @Test
    @DisplayName("A table named without a schema passes")
    void plainTablePasses() {
        assertDoesNotThrow(() -> PersistenceBoundaryRule.noHardcodedSchema().check(importing(PlainInvoice.class)));
    }

    @Test
    @DisplayName("A plugin class that uses Spring's @Transactional, a TransactionTemplate or JTA's @Transactional fails")
    void transactionApiFails() {
        String message = failureOf(PersistenceBoundaryRule.noSpringTransactionApi(), ManagesTransactions.class);

        for (String type : List.of("<org.springframework.transaction.annotation.Transactional>",
                "<org.springframework.transaction.support.TransactionTemplate>", "<jakarta.transaction.Transactional>")) {
            assertTrue(message.contains(type), type + " in " + message);
        }
    }

    @Test
    @DisplayName("A class on the transaction list and its nested class pass the transaction rule, and only that rule")
    void listedTransactionUserPassesItsRuleOnly() {
        JavaClasses listed = importing(ListedTransactionalService.class, ListedTransactionalService.Inner.class);

        assertDoesNotThrow(() -> PersistenceBoundaryRule.noSpringTransactionApi().check(listed));
        AssertionError error = assertThrows(AssertionError.class, () -> PersistenceBoundaryRule.noJdbcApi().check(listed));
        assertTrue(error.getMessage().contains(ListedTransactionalService.class.getName() + ".jdbc()"), error.getMessage());
    }

    @Test
    @DisplayName("An unlisted class still fails the transaction rule in a module that lists another class")
    void unlistedTransactionUserNextToAListedOneFails() {
        AssertionError error = assertThrows(AssertionError.class, () -> PersistenceBoundaryRule.noSpringTransactionApi()
            .check(importing(ListedTransactionalService.class, ManagesTransactions.class)));

        assertTrue(error.getMessage().contains(ManagesTransactions.class.getName() + ".save()"), error.getMessage());
        assertFalse(error.getMessage().contains(ListedTransactionalService.class.getName()), error.getMessage());
    }

    @Test
    @DisplayName("A plugin configuration that lets the container build repositories, scan entities or components fails")
    void containerManagedPersistenceFails() {
        String message = failureOf(PersistenceBoundaryRule.noContainerManagedPersistence(), WiresPersistence.class);

        for (String type : List.of("<org.springframework.data.jpa.repository.config.EnableJpaRepositories>",
                "<org.springframework.boot.persistence.autoconfigure.EntityScan>",
                "<org.springframework.context.annotation.ComponentScan>",
                "<org.springframework.context.annotation.ComponentScan$Filter>",
                "<org.springframework.data.jpa.repository.support.JpaRepositoryFactory>")) {
            assertTrue(message.contains(type), type + " in " + message);
        }
    }

    @Test
    @DisplayName("A repository interface with the container's @Repository stereotype fails")
    void stereotypedRepositoryFails() {
        String message = failureOf(PersistenceBoundaryRule.noContainerManagedPersistence(), StereotypedOrders.class);

        assertTrue(message.contains("<org.springframework.stereotype.Repository>"), message);
        assertFalse(message.contains("<org.springframework.data.repository.Repository>"), message);
    }

    @Test
    @DisplayName("A declared repository passes: Spring Data's marker interface, @Query and @Param are not the container's")
    void declaredRepositoryPasses() {
        assertDoesNotThrow(() -> PersistenceBoundaryRule.noContainerManagedPersistence()
            .check(importing(DeclaredOrders.class)));
    }

    @Test
    @DisplayName("A class on the container list and its nested class pass the container rule, and only that rule")
    void listedContainerUserPassesItsRuleOnly() {
        JavaClasses listed = importing(ListedPersistenceConfiguration.class, ListedPersistenceConfiguration.Inner.class);

        assertDoesNotThrow(() -> PersistenceBoundaryRule.noContainerManagedPersistence().check(listed));
        AssertionError error = assertThrows(AssertionError.class, () -> PersistenceBoundaryRule.noJdbcApi().check(listed));
        assertTrue(error.getMessage().contains(ListedPersistenceConfiguration.class.getName() + ".jdbc()"),
            error.getMessage());
    }

    @Test
    @DisplayName("An unlisted class still fails the container rule in a module that lists another class")
    void unlistedContainerUserNextToAListedOneFails() {
        AssertionError error = assertThrows(AssertionError.class, () -> PersistenceBoundaryRule
            .noContainerManagedPersistence().check(importing(ListedPersistenceConfiguration.class, WiresPersistence.class)));

        assertTrue(error.getMessage().contains(WiresPersistence.class.getName()), error.getMessage());
        assertFalse(error.getMessage().contains(ListedPersistenceConfiguration.class.getName()), error.getMessage());
    }

    @Test
    @DisplayName("A plugin entity that uses the persistence API outside the whitelist fails, judged by what it writes")
    void persistenceApiOutsideWhitelistFails() {
        String message = failureOf(PersistenceBoundaryRule.noPersistenceApiOutsideWhitelist(), OutsideWhitelist.class);

        for (String type : List.of("<jakarta.persistence.GeneratedValue>", "<jakarta.persistence.GenerationType>",
                "<jakarta.persistence.Lob>", "<org.hibernate.annotations.CreationTimestamp>",
                "<jakarta.persistence.EntityManager>", "<jakarta.persistence.EntityNotFoundException.<init>()>")) {
            assertTrue(message.contains(type), type + " in " + message);
        }
        // Whitelisted, and the default of @CreationTimestamp's member: neither is the class's own use.
        for (String type : List.of("<jakarta.persistence.Entity>", "<jakarta.persistence.Id>",
                "<org.hibernate.annotations.SourceType>")) {
            assertFalse(message.contains(type), type + " in " + message);
        }
    }

    @Test
    @DisplayName("An entity and repositories written only with the whitelist pass, their annotations' defaults included")
    void whitelistedMappingAndRepositoriesPass() {
        assertDoesNotThrow(() -> PersistenceBoundaryRule.noPersistenceApiOutsideWhitelist().check(importing(
            WhitelistedOrder.class, WhitelistedOrder.Status.class, WhitelistedOrders.class, DeclaredOrders.class,
            JpqlOrders.class)));
    }

    @Test
    @DisplayName("@JdbcTypeCode with a type code other than JSON fails, and so does @Modifying that clears unflushed")
    void typeCodeAndClearingAreChecked() {
        assertTrue(failureOf(PersistenceBoundaryRule.noPersistenceApiOutsideWhitelist(), VarcharDocument.class)
            .contains(VarcharDocument.class.getName() + ".body> maps with @JdbcTypeCode(12), not SqlTypes.JSON (3001)"));
        assertTrue(failureOf(PersistenceBoundaryRule.noPersistenceApiOutsideWhitelist(), ClearingOrders.class)
            .contains(ClearingOrders.class.getName() + ".closeAll()> clears the persistence context without flushing it"));
    }

    @Test
    @DisplayName("A plugin's own query rewriter fails, and so does a check constraint set on a whitelisted @Table")
    void rewriterAndNestedValueFail() {
        assertTrue(failureOf(PersistenceBoundaryRule.noPersistenceApiOutsideWhitelist(), RewritesQueries.class)
            .contains("<org.springframework.data.jpa.repository.QueryRewriter>"));
        String message = failureOf(PersistenceBoundaryRule.noPersistenceApiOutsideWhitelist(), CheckedInvoice.class);
        assertTrue(message.contains("names <jakarta.persistence.CheckConstraint> in @Table(check)"), message);
        assertFalse(message.contains("<jakarta.persistence.Table>"), message);
    }

    @Test
    @DisplayName("DDL written into a whitelisted mapping fails: a column type, a fragment, a comment, a foreign key, nested too")
    void ddlInMappingFails() {
        String message = failureOf(PersistenceBoundaryRule.noPersistenceApiOutsideWhitelist(), DdlInMapping.class);
        String entity = "Class <" + DdlInMapping.class.getName() + "> writes DDL into the mapping: ";
        String field = DdlInMapping.class.getName() + ".";

        assertTrue(message.contains("was violated (8 times)"), message);
        for (String says : List.of(entity + "@Table(comment = \"documents\")",
                entity + "@Table(options = \"with (fillfactor = 70)\")",
                entity + "@Index(options = \"where kind is not null\")",
                field + "body> writes DDL into the mapping: @Column(columnDefinition = \"jsonb\")",
                field + "kind> writes DDL into the mapping: @Column(options = \"default 'draft'\")",
                field + "kind> writes DDL into the mapping: @Column(comment = \"the document's kind\")",
                field + "parent> writes DDL into the mapping: @JoinColumn(columnDefinition = \"varchar(64)\")",
                field + "parent> writes DDL into the mapping: @ForeignKey(foreignKeyDefinition = "
                    + "\"foreign key (parent_id) references document\")")) {
            assertTrue(message.contains(says), says + " in " + message);
        }
    }

    @Test
    @DisplayName("A DDL member written with an empty value fails too: a class is judged by what it writes")
    void emptyDdlMemberFails() {
        String message = failureOf(PersistenceBoundaryRule.noPersistenceApiOutsideWhitelist(), EmptyColumnDefinition.class);

        assertTrue(message.contains(EmptyColumnDefinition.class.getName()
            + ".text> writes DDL into the mapping: @Column(columnDefinition = \"\")"), message);
    }

    @Test
    @DisplayName("The whitelist rule leaves the container's Spring Data, native SQL and Redis to their own rules")
    void whitelistLeavesOtherRulesTheirParts() {
        assertDoesNotThrow(() -> PersistenceBoundaryRule.noPersistenceApiOutsideWhitelist().check(importing(
            WiresPersistence.class, NativeOrders.class, NamedNativeOrder.class, UnlistedRedisClient.class)));
    }

    @Test
    @DisplayName("A class on the whitelist list and its nested class pass the whitelist rule, DDL in the mapping included, "
        + "and only that rule")
    void listedOutsideWhitelistUserPassesItsRuleOnly() {
        JavaClasses listed = importing(ListedLegacyEntity.class, ListedLegacyEntity.Inner.class);

        assertDoesNotThrow(() -> PersistenceBoundaryRule.noPersistenceApiOutsideWhitelist().check(listed));
        AssertionError error = assertThrows(AssertionError.class, () -> PersistenceBoundaryRule.noJdbcApi().check(listed));
        assertTrue(error.getMessage().contains(ListedLegacyEntity.class.getName() + ".jdbc()"), error.getMessage());
    }

    @Test
    @DisplayName("An unlisted class still fails the whitelist rule in a module that lists another class")
    void unlistedOutsideWhitelistUserNextToAListedOneFails() {
        AssertionError error = assertThrows(AssertionError.class, () -> PersistenceBoundaryRule
            .noPersistenceApiOutsideWhitelist().check(importing(ListedLegacyEntity.class, OutsideWhitelist.class)));

        assertTrue(error.getMessage().contains(OutsideWhitelist.class.getName()), error.getMessage());
        assertFalse(error.getMessage().contains(ListedLegacyEntity.class.getName()), error.getMessage());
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
        return List.of(PersistenceBoundaryRule.noJdbcApi(), PersistenceBoundaryRule.noOtherDataAccessApi(),
            PersistenceBoundaryRule.noNativeSql(), PersistenceBoundaryRule.noHardcodedSchema(),
            PersistenceBoundaryRule.noSpringTransactionApi(), PersistenceBoundaryRule.noContainerManagedPersistence(),
            PersistenceBoundaryRule.noPersistenceApiOutsideWhitelist());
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
