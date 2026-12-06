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

import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaAnnotation;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaEnumConstant;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.domain.JavaParameter;
import com.tngtech.archunit.core.domain.PackageMatchers;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * A plugin reaches its data only through {@code PersistenceCapability} (root A-13, BRX-RS-DATA-024, DATA-025): it maps
 * its entities, declares Spring Data repository interfaces queried in JPQL, takes them from the capability and works in
 * the unit of work the runtime opens for it. The runtime's persistence adapter holds the connections, the ORM, the
 * transactions and the migrations, and turns failures into {@code PersistenceCapabilityException} codes.
 *
 * <p>Each rule refuses one part of DATA-025's list. A rule checks every class the module's test imports, whatever its
 * package, and fails when the test imports none (standard-link plan queue item 23, D185). JDBC drivers and connection
 * pools are refused by {@link NoInfrastructureSdkRule#noJdbcDriverOrPool()}.</p>
 *
 * @author Brix Architecture Team
 * @since 3.2.0
 */
public final class PersistenceBoundaryRule {

    /** JDBC: the JDK's {@code java.sql} and {@code javax.sql}, and Spring's JDBC templates and data source support. */
    private static final String[] JDBC = {
        "java.sql..", "javax.sql..", "org.springframework.jdbc.."
    };

    /**
     * The other ways to data: Spring's ORM and DAO support, their exception types included; the migration engines; the
     * SQL and ORM libraries other than the whitelisted Jakarta Persistence and Spring Data; the reactive drivers' SPI.
     */
    private static final String[] OTHER_DATA_ACCESS = {
        "org.springframework.orm..", "org.springframework.dao..",
        "org.flywaydb..", "liquibase..",
        "org.jooq..", "org.apache.ibatis..", "org.mybatis..", "com.baomidou..", "com.querydsl..",
        "org.eclipse.persistence..", "org.apache.openjpa..",
        "io.r2dbc.."
    };

    /** The deprecated capability that hands a plugin the database's dialect and names (root BRX-RS-DATA-041). */
    public static final String DATABASE_CAPABILITY = "io.runtime.sdk.capability.DatabaseCapability";

    /** Spring's transaction API and JTA: annotations, templates, managers, synchronizations, transactional events. */
    private static final String[] TRANSACTION_API = {
        "org.springframework.transaction..", "jakarta.transaction..", "javax.transaction.."
    };

    /** Where a module lists its classes that used Spring's transaction API or JTA when the rule reached them. */
    public static final String KNOWN_TRANSACTION_USERS = "META-INF/brix/guard/spring-transaction-users.txt";

    /**
     * The container's ways to repositories and entities: Spring Data's repository configuration
     * ({@code @EnableJpaRepositories}, {@code @EnableJpaAuditing}, the bootstrap modes and extensions), Spring Data's
     * repository factories and the infrastructure behind them, and Spring Boot's entity scan ({@code @EntityScan}, its
     * scanner and scanned packages; Spring Boot 4's package and Spring Boot 3's). The whitelisted repository interfaces,
     * {@code @Query}, {@code @Modifying}, {@code @Lock} and {@code @Param} live in other packages (DATA-024).
     */
    private static final String[] CONTAINER_PERSISTENCE = {
        "org.springframework.data.jpa.repository.config..", "org.springframework.data.repository.config..",
        "org.springframework.data.jpa.repository.support..", "org.springframework.data.repository.core..",
        "org.springframework.data.repository.support..",
        "org.springframework.boot.persistence..", "org.springframework.boot.autoconfigure.domain.."
    };

    /** The container's repository stereotype and its component scan, with their nested types. */
    private static final Set<String> CONTAINER_PERSISTENCE_TYPES = Set.of(
        "org.springframework.stereotype.Repository",
        "org.springframework.context.annotation.ComponentScan", "org.springframework.context.annotation.ComponentScans");

    /**
     * Where a module lists its classes that let the container build repositories, register entities or scan components
     * when the rule reached them.
     */
    public static final String KNOWN_CONTAINER_PERSISTENCE_USERS = "META-INF/brix/guard/container-persistence-users.txt";

    /** The persistence API DATA-024's whitelist governs. */
    private static final String[] PERSISTENCE_API = {
        "jakarta.persistence..", "javax.persistence..", "org.hibernate..", "org.springframework.data.."
    };

    /**
     * DATA-024's whitelist, with D186's reading of "等" for the associations: the Jakarta Persistence mappings and
     * callbacks, the association annotations with their attribute types and the repeatable containers,
     * {@code @JdbcTypeCode} (JSON only, checked on its value) with {@code SqlTypes}, Spring Data's declarative repository
     * types, and {@code Specification}. A whitelisted type's nested types go with it, as {@code Sort.Direction} with
     * {@code Sort}.
     */
    private static final Set<String> WHITELIST = Set.of(
        // DATA-024 item 1: mappings and callbacks
        "jakarta.persistence.Entity", "jakarta.persistence.Table", "jakarta.persistence.Index",
        "jakarta.persistence.UniqueConstraint", "jakarta.persistence.MappedSuperclass", "jakarta.persistence.Id",
        "jakarta.persistence.EmbeddedId", "jakarta.persistence.Column", "jakarta.persistence.Embeddable",
        "jakarta.persistence.Embedded", "jakarta.persistence.Enumerated", "jakarta.persistence.EnumType",
        "jakarta.persistence.Version", "jakarta.persistence.Convert", "jakarta.persistence.Converts",
        "jakarta.persistence.Converter", "jakarta.persistence.AttributeConverter", "jakarta.persistence.Transient",
        "jakarta.persistence.PrePersist", "jakarta.persistence.PreUpdate", "jakarta.persistence.PreRemove",
        "jakarta.persistence.PostPersist", "jakarta.persistence.PostUpdate", "jakarta.persistence.PostRemove",
        "jakarta.persistence.PostLoad", "jakarta.persistence.LockModeType",
        // DATA-024 item 1: associations between the owner's entities, "等" as D186 reads it
        "jakarta.persistence.ManyToOne", "jakarta.persistence.OneToMany", "jakarta.persistence.OneToOne",
        "jakarta.persistence.JoinColumn", "jakarta.persistence.ManyToMany", "jakarta.persistence.JoinColumns",
        "jakarta.persistence.JoinTable", "jakarta.persistence.MapsId", "jakarta.persistence.OrderBy",
        "jakarta.persistence.OrderColumn", "jakarta.persistence.ForeignKey", "jakarta.persistence.FetchType",
        "jakarta.persistence.CascadeType", "jakarta.persistence.ConstraintMode",
        // DATA-024 item 2
        "org.hibernate.annotations.JdbcTypeCode", "org.hibernate.type.SqlTypes",
        // DATA-024 item 3
        "org.springframework.data.repository.Repository", "org.springframework.data.repository.CrudRepository",
        "org.springframework.data.repository.ListCrudRepository",
        "org.springframework.data.repository.PagingAndSortingRepository",
        "org.springframework.data.repository.ListPagingAndSortingRepository",
        "org.springframework.data.jpa.repository.JpaRepository",
        "org.springframework.data.jpa.repository.JpaSpecificationExecutor",
        "org.springframework.data.jpa.repository.Query", "org.springframework.data.jpa.repository.Modifying",
        "org.springframework.data.jpa.repository.Lock", "org.springframework.data.repository.query.Param",
        "org.springframework.data.domain.Pageable", "org.springframework.data.domain.PageRequest",
        "org.springframework.data.domain.Sort", "org.springframework.data.domain.Page",
        "org.springframework.data.domain.Slice", "org.springframework.data.domain.Persistable",
        // DATA-024 item 4
        "org.springframework.data.jpa.domain.Specification");

    /** D186: the Criteria API, which only a Specification reaches once EntityManager is refused, and the static metamodel. */
    private static final String[] WHITELISTED_PACKAGES = {"jakarta.persistence.criteria..", "jakarta.persistence.metamodel.."};

    /** Hibernate's JSON type code ({@code SqlTypes.JSON}), the only one {@code @JdbcTypeCode} may name. */
    private static final int SQL_TYPES_JSON = 3001;

    private static final String JDBC_TYPE_CODE = "org.hibernate.annotations.JdbcTypeCode";
    private static final String MODIFYING = "org.springframework.data.jpa.repository.Modifying";

    /**
     * DATA-024 item 5 (root 3.5.0, D207): the members of the whitelisted Jakarta Persistence annotations that write DDL
     * into a mapping, a column's type, a fragment of a statement, a comment or a foreign key's definition. The migrations
     * hold them, and the dialect derives a column's type from the Java type, {@code length}, {@code precision} and
     * {@code scale}. A class that writes one fails, with an empty value too. {@code check} fails with its annotation,
     * {@code CheckConstraint}, which the whitelist does not list.
     */
    private static final List<String> DDL_MEMBERS = List.of("columnDefinition", "options", "comment", "foreignKeyDefinition");

    private static final String JAKARTA_PERSISTENCE = "jakarta.persistence.";

    /**
     * Where a module lists its classes that already used the persistence API outside DATA-024's whitelist when the rule
     * reached them.
     */
    public static final String KNOWN_OUTSIDE_WHITELIST_USERS = "META-INF/brix/guard/persistence-outside-whitelist-users.txt";

    /** Spring Data's query annotation: JPQL unless {@code nativeQuery = true}. */
    private static final String QUERY = "org.springframework.data.jpa.repository.Query";

    /** Spring Data's native query and stored procedure annotations. */
    private static final Set<String> NATIVE_METHOD_ANNOTATIONS = Set.of(
        "org.springframework.data.jpa.repository.NativeQuery",
        "org.springframework.data.jpa.repository.query.Procedure");

    /** Jakarta Persistence's named native queries, stored procedures and their result mappings. */
    private static final Set<String> NATIVE_TYPE_ANNOTATIONS = Set.of(
        "jakarta.persistence.NamedNativeQuery", "jakarta.persistence.NamedNativeQueries",
        "jakarta.persistence.NamedStoredProcedureQuery", "jakarta.persistence.NamedStoredProcedureQueries",
        "jakarta.persistence.SqlResultSetMapping", "jakarta.persistence.SqlResultSetMappings",
        "javax.persistence.NamedNativeQuery", "javax.persistence.NamedNativeQueries",
        "javax.persistence.NamedStoredProcedureQuery", "javax.persistence.NamedStoredProcedureQueries",
        "javax.persistence.SqlResultSetMapping", "javax.persistence.SqlResultSetMappings");

    /** The methods that run native SQL or a stored procedure, on Jakarta Persistence's and Hibernate's types. */
    private static final Set<String> NATIVE_CALLS = Set.of(
        "createNativeQuery", "createNativeMutationQuery", "createStoredProcedureQuery",
        "createNamedStoredProcedureQuery", "createStoredProcedureCall", "createSQLQuery");

    /** JPQL's escapes to the database: {@code FUNCTION('name', ...)}, and Hibernate's {@code sql('...')}. */
    private static final Pattern JPQL_TO_DATABASE = Pattern.compile("\\b(function|sql)\\s*\\(", Pattern.CASE_INSENSITIVE);

    /** The mapping annotations that may name a table, and with it a schema or a catalog. */
    private static final Set<String> TABLE_ANNOTATIONS = Set.of(
        "jakarta.persistence.Table", "jakarta.persistence.JoinTable", "jakarta.persistence.CollectionTable",
        "jakarta.persistence.SecondaryTable", "jakarta.persistence.SequenceGenerator", "jakarta.persistence.TableGenerator",
        "javax.persistence.Table", "javax.persistence.JoinTable", "javax.persistence.CollectionTable",
        "javax.persistence.SecondaryTable", "javax.persistence.SequenceGenerator", "javax.persistence.TableGenerator");

    private PersistenceBoundaryRule() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Refuses JDBC: a connection, a {@code DataSource}, a JDBC template, SQL of the plugin's own.
     *
     * @return ArchUnit rule instance
     */
    public static ArchRule noJdbcApi() {
        return noClasses()
                .should().dependOnClassesThat()
                .resideInAnyPackage(JDBC)
                .because("root A-13, DATA-025: a plugin holds no connection, DataSource or JDBC template and runs no SQL "
                        + "of its own. Use the repositories and the unit of work of PersistenceCapability");
    }

    /**
     * Refuses the other ways to data: Spring ORM and DAO, the migration engines, other SQL and ORM libraries, R2DBC and
     * {@value #DATABASE_CAPABILITY}.
     *
     * @return ArchUnit rule instance
     */
    public static ArchRule noOtherDataAccessApi() {
        return noClasses()
                .should().dependOnClassesThat()
                .resideInAnyPackage(OTHER_DATA_ACCESS)
                .orShould().dependOnClassesThat()
                .haveFullyQualifiedName(DATABASE_CAPABILITY)
                .because("root A-13, DATA-025, DATA-031, DATA-041, DATA-042: a plugin uses no other ORM, SQL library or "
                        + "migration engine, no Spring ORM or DAO support and no DatabaseCapability, and judges no ORM "
                        + "or database exception type. Data goes through PersistenceCapability, the runtime runs the "
                        + "migrations, and failures arrive as PersistenceCapabilityException codes");
    }

    /**
     * Refuses Spring's transaction API and JTA: {@code @Transactional}, {@code TransactionTemplate}, a transaction
     * manager, transaction synchronizations and transactional event listeners. A class listed in
     * {@value #KNOWN_TRANSACTION_USERS} of its module is let through, by this rule only, its nested classes too.
     *
     * <p>A module may hold nothing but listed classes, so the rule selects every class and its condition lets the listed
     * ones through (see {@link KnownViolations}).</p>
     *
     * @return ArchUnit rule instance
     */
    public static ArchRule noSpringTransactionApi() {
        return classes()
                .should(new NotDependOnUnlisted("not use Spring's transaction API or JTA", TRANSACTION_API, Set.of(),
                        KnownViolations.read(KNOWN_TRANSACTION_USERS, KnownViolations.classLoader())))
                .because("root A-13, DATA-025, DATA-028, DATA-029: the runtime opens the owner's unit of work around "
                        + "every entry; narrow a part of it with PersistenceCapability.unitOfWork(), never with "
                        + "@Transactional, a TransactionTemplate or a transaction manager. A class that already did is "
                        + "listed in " + KNOWN_TRANSACTION_USERS + " of its module, and the lists only shrink");
    }

    /**
     * Refuses the container's ways to repositories and entities: {@code @EnableJpaRepositories} and the rest of Spring
     * Data's repository configuration, Spring Data's repository factories and the infrastructure behind them, Spring
     * Boot's {@code @EntityScan} with its scanner and scanned packages, the {@code @Repository} stereotype and
     * {@code @ComponentScan}. A class listed in {@value #KNOWN_CONTAINER_PERSISTENCE_USERS} of its module is let
     * through, by this rule only, its nested classes too.
     *
     * <p>A module may hold nothing but listed classes, so the rule selects every class and its condition lets the listed
     * ones through (see {@link KnownViolations}).</p>
     *
     * @return ArchUnit rule instance
     */
    public static ArchRule noContainerManagedPersistence() {
        return classes()
                .should(new NotDependOnUnlisted("not let the container build repositories, register entities or scan "
                        + "components", CONTAINER_PERSISTENCE, CONTAINER_PERSISTENCE_TYPES,
                        KnownViolations.read(KNOWN_CONTAINER_PERSISTENCE_USERS, KnownViolations.classLoader())))
                .because("root A-13, DATA-025, DATA-026, DATA-027: a plugin declares its repository interfaces and "
                        + "takes each from PersistenceCapability.repository(Class) in its handler factory; the runtime "
                        + "creates it for the owner's persistence unit and checks it at startup, and registers the "
                        + "owner's entities from the manifest. The container neither builds, scans nor injects them. "
                        + "A class that already let it is listed in " + KNOWN_CONTAINER_PERSISTENCE_USERS
                        + " of its module, and the lists only shrink");
    }

    /**
     * Refuses the persistence API outside DATA-024's whitelist, read with D186: any other Jakarta Persistence type (such
     * as {@code @GeneratedValue}, {@code @Lob}, {@code @ElementCollection}, {@code EntityManager} or an exception type),
     * all of {@code javax.persistence}, Hibernate beyond {@code @JdbcTypeCode} and {@code SqlTypes}, and Spring Data
     * beyond its declarative repository types. Also refuses {@code @JdbcTypeCode} with a type code other than JSON,
     * {@code @Modifying(clearAutomatically = true)} without {@code flushAutomatically = true}, and DDL written into a
     * mapping: {@code columnDefinition}, {@code options}, {@code comment} or {@code foreignKeyDefinition} on a whitelisted
     * Jakarta Persistence annotation, nested ones included (DATA-024 item 5, D207). A class is judged by what it
     * writes: an annotation counts with the annotation type and the values set on it, not with the defaults of its
     * members ({@code @Query}'s default query rewriter belongs to {@code @Query}). What other rules refuse is left to
     * them: Spring Data Redis, the container's repository configuration and factories
     * ({@link #noContainerManagedPersistence()}) and the native SQL annotations ({@link #noNativeSql()}). A class listed
     * in {@value #KNOWN_OUTSIDE_WHITELIST_USERS} of its module is let through, by this rule only, its nested classes too.
     *
     * @return ArchUnit rule instance
     */
    public static ArchRule noPersistenceApiOutsideWhitelist() {
        return classes()
                .should(new UseOnlyWhitelistedPersistenceApi(
                        KnownViolations.read(KNOWN_OUTSIDE_WHITELIST_USERS, KnownViolations.classLoader())))
                .because("root A-13, DATA-024, DATA-025: a plugin maps its entities with the whitelisted Jakarta "
                        + "Persistence annotations and portable metadata, leaving column types, comments and foreign key "
                        + "definitions to the migrations, takes its keys from IdGeneratorCapability, declares Spring Data "
                        + "repository interfaces queried in JPQL and receives failures as PersistenceCapabilityException "
                        + "codes; anything else waits for a root RFC. A class that already used more is listed in "
                        + KNOWN_OUTSIDE_WHITELIST_USERS + " of its module, and the lists only shrink");
    }

    /**
     * Refuses native SQL in any form: {@code @Query(nativeQuery = true)}, {@code @NativeQuery}, {@code @Procedure}, named
     * native queries, stored procedures and their result mappings, calls to {@code createNativeQuery} and the other
     * methods that run native SQL or a stored procedure, and JPQL that calls a database function through
     * {@code FUNCTION(...)} or {@code sql(...)}.
     *
     * @return ArchUnit rule instance
     */
    public static ArchRule noNativeSql() {
        return classes()
                .should(new ArchCondition<JavaClass>("not use native SQL, stored procedures or database functions") {
                    @Override
                    public void check(JavaClass type, ConditionEvents events) {
                        for (JavaAnnotation<?> annotation : type.getAnnotations()) {
                            if (NATIVE_TYPE_ANNOTATIONS.contains(annotation.getRawType().getName())) {
                                events.add(SimpleConditionEvent.violated(type, type.getName() + " declares native SQL: @"
                                        + annotation.getRawType().getSimpleName()));
                            }
                        }
                        for (JavaMethod method : type.getMethods()) {
                            checkQueries(method, events);
                        }
                        for (JavaMethodCall call : type.getMethodCallsFromSelf()) {
                            String owner = call.getTargetOwner().getName();
                            if (NATIVE_CALLS.contains(call.getName()) && (owner.startsWith("jakarta.persistence.")
                                    || owner.startsWith("javax.persistence.") || owner.startsWith("org.hibernate."))) {
                                events.add(SimpleConditionEvent.violated(type, call.getOrigin().getFullName()
                                        + " runs native SQL: calls " + owner + "." + call.getName()));
                            }
                        }
                    }
                })
                .because("root A-13, DATA-025, DATA-030: a plugin queries in JPQL, which the runtime resolves against the "
                        + "owner's entities on every supported database; native SQL, stored procedures and database "
                        + "functions tie it to one database. Lock rows with @Lock, keep versions with @Version");
    }

    /**
     * Refuses a mapping that names a schema or a catalog: {@code schema} or {@code catalog} on {@code @Table},
     * {@code @JoinTable}, {@code @CollectionTable}, {@code @SecondaryTable} and the generators, or a table name with a dot.
     *
     * @return ArchUnit rule instance
     */
    public static ArchRule noHardcodedSchema() {
        return classes()
                .should(new ArchCondition<JavaClass>("not name a schema or a catalog in a mapping") {
                    @Override
                    public void check(JavaClass type, ConditionEvents events) {
                        checkTables(type, type.getName(), type.getAnnotations(), events);
                        for (JavaField field : type.getFields()) {
                            checkTables(type, field.getFullName(), field.getAnnotations(), events);
                        }
                        for (JavaMethod method : type.getMethods()) {
                            checkTables(type, method.getFullName(), method.getAnnotations(), events);
                        }
                    }
                })
                .because("root DATA-025, DATA-037: a mapping names no schema; the persistence adapter binds the owner's "
                        + "persistence unit to the schema derived from the manifest's storageId");
    }

    /**
     * A class depends on nothing in the given packages and on none of the given types or their nested types, unless its
     * module lists it.
     */
    private static final class NotDependOnUnlisted extends ArchCondition<JavaClass> {

        private final PackageMatchers packages;
        private final Set<String> types;
        private final Set<String> known;

        NotDependOnUnlisted(String description, String[] packages, Set<String> types, Set<String> known) {
            super(description);
            this.packages = PackageMatchers.of(packages);
            this.types = types;
            this.known = known;
        }

        @Override
        public void check(JavaClass type, ConditionEvents events) {
            if (KnownViolations.listed(type.getName(), known)) {
                return;
            }
            for (Dependency dependency : type.getDirectDependenciesFromSelf()) {
                JavaClass target = dependency.getTargetClass().getBaseComponentType();
                if (packages.test(target.getPackageName()) || KnownViolations.listed(target.getName(), types)) {
                    events.add(SimpleConditionEvent.violated(type, dependency.getDescription()));
                }
            }
        }
    }

    /**
     * A class uses the persistence API only as DATA-024 whitelists it, unless its module lists it. Annotation
     * dependencies are judged by what the class writes: ArchUnit also counts the defaults of an annotation's members,
     * which belong to the annotation, so they are set aside and the annotations are walked here instead.
     */
    private static final class UseOnlyWhitelistedPersistenceApi extends ArchCondition<JavaClass> {

        private static final String ANNOTATED_WITH = " is annotated with <";
        private static final String ANNOTATION_MEMBER = " has annotation member of type <";

        private final PackageMatchers persistence = PackageMatchers.of(PERSISTENCE_API);
        private final PackageMatchers whitelistedPackages = PackageMatchers.of(WHITELISTED_PACKAGES);
        private final PackageMatchers judgedElsewhere =
                PackageMatchers.of(with(CONTAINER_PERSISTENCE, "org.springframework.data.redis.."));
        private final Set<String> known;

        UseOnlyWhitelistedPersistenceApi(Set<String> known) {
            super("only use the persistence API that DATA-024 whitelists");
            this.known = known;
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
                checkAnnotation(type, where, annotation, events);
            }
        }

        private void checkAnnotation(JavaClass type, String where, JavaAnnotation<?> annotation, ConditionEvents events) {
            if (refused(annotation.getRawType())) {
                events.add(SimpleConditionEvent.violated(type, where + ANNOTATED_WITH + annotation.getRawType().getName()
                        + ">"));
            }
            checkMembers(type, where, annotation, events);
        }

        /**
         * The values a class sets on an annotation: the two whitelisted annotations whose values matter, and the DDL
         * members of the whitelisted Jakarta Persistence annotations.
         */
        private void checkMembers(JavaClass type, String where, JavaAnnotation<?> annotation, ConditionEvents events) {
            String name = annotation.getRawType().getName();
            if (JDBC_TYPE_CODE.equals(name)) {
                Object code = annotation.get("value").orElse(null);
                if (!Integer.valueOf(SQL_TYPES_JSON).equals(code)) {
                    events.add(SimpleConditionEvent.violated(type, where + " maps with @JdbcTypeCode(" + code
                            + "), not SqlTypes.JSON (" + SQL_TYPES_JSON + ")"));
                }
            }
            if (MODIFYING.equals(name) && Boolean.TRUE.equals(annotation.get("clearAutomatically").orElse(false))
                    && !Boolean.TRUE.equals(annotation.get("flushAutomatically").orElse(false))) {
                events.add(SimpleConditionEvent.violated(type, where + " clears the persistence context without "
                        + "flushing it: @Modifying(clearAutomatically = true) without flushAutomatically = true"));
            }
            if (name.startsWith(JAKARTA_PERSISTENCE) && WHITELIST.contains(name)) {
                for (String member : DDL_MEMBERS) {
                    if (annotation.hasExplicitlyDeclaredProperty(member)) {
                        events.add(SimpleConditionEvent.violated(type, where + " writes DDL into the mapping: @"
                                + annotation.getRawType().getSimpleName() + "(" + member + " = \""
                                + annotation.getExplicitlyDeclaredProperty(member) + "\")"));
                    }
                }
            }
            for (String property : annotation.getProperties().keySet()) {
                if (annotation.hasExplicitlyDeclaredProperty(property)) {
                    checkValue(type, where, annotation, property, annotation.getExplicitlyDeclaredProperty(property),
                            events);
                }
            }
        }

        private void checkValue(JavaClass type, String where, JavaAnnotation<?> annotation, String property, Object value,
                ConditionEvents events) {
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

        private boolean refused(JavaClass target) {
            JavaClass base = target.getBaseComponentType();
            String packageName = base.getPackageName();
            String name = base.getName();
            return persistence.test(packageName) && !whitelistedPackages.test(packageName)
                    && !judgedElsewhere.test(packageName) && !KnownViolations.listed(name, WHITELIST)
                    && !NATIVE_TYPE_ANNOTATIONS.contains(name) && !NATIVE_METHOD_ANNOTATIONS.contains(name);
        }
    }

    private static String[] with(String[] packages, String... more) {
        String[] all = Arrays.copyOf(packages, packages.length + more.length);
        System.arraycopy(more, 0, all, packages.length, more.length);
        return all;
    }

    private static void checkQueries(JavaMethod method, ConditionEvents events) {
        JavaClass owner = method.getOwner();
        for (JavaAnnotation<?> annotation : method.getAnnotations()) {
            String name = annotation.getRawType().getName();
            if (NATIVE_METHOD_ANNOTATIONS.contains(name)) {
                events.add(SimpleConditionEvent.violated(owner, method.getFullName() + " declares native SQL: @"
                        + annotation.getRawType().getSimpleName()));
            }
            if (!QUERY.equals(name)) {
                continue;
            }
            if (Boolean.TRUE.equals(annotation.get("nativeQuery").orElse(false))) {
                events.add(SimpleConditionEvent.violated(owner, method.getFullName()
                        + " declares native SQL: @Query(nativeQuery = true)"));
            }
            for (String part : List.of("value", "countQuery")) {
                annotation.get(part).map(String::valueOf).filter(query -> JPQL_TO_DATABASE.matcher(query).find())
                        .ifPresent(query -> events.add(SimpleConditionEvent.violated(owner, method.getFullName()
                                + " calls a database function in its JPQL (" + part + "): " + query)));
            }
        }
    }

    private static void checkTables(JavaClass type, String where, Iterable<? extends JavaAnnotation<?>> annotations,
            ConditionEvents events) {
        for (JavaAnnotation<?> annotation : annotations) {
            checkTable(type, where, annotation, events);
        }
    }

    private static void checkTable(JavaClass type, String where, JavaAnnotation<?> annotation, ConditionEvents events) {
        String simpleName = annotation.getRawType().getSimpleName();
        if (TABLE_ANNOTATIONS.contains(annotation.getRawType().getName())) {
            for (String part : List.of("schema", "catalog")) {
                annotation.get(part).map(String::valueOf).filter(value -> !value.isBlank())
                        .ifPresent(value -> events.add(SimpleConditionEvent.violated(type, where + " names " + part
                                + " '" + value + "' in @" + simpleName)));
            }
            annotation.get("name").map(String::valueOf).filter(value -> value.contains("."))
                    .ifPresent(value -> events.add(SimpleConditionEvent.violated(type, where + " names table '" + value
                            + "' with a schema in @" + simpleName)));
        }
        for (Object value : annotation.getProperties().values()) {
            for (Object element : value instanceof Object[] array ? List.of(array) : List.of(value)) {
                if (element instanceof JavaAnnotation<?> nested) {
                    checkTable(type, where, nested, events);
                }
            }
        }
    }
}
