/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.architecture.guard.rules;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.domain.JavaMethodReference;
import com.tngtech.archunit.lang.ArchRule;

/**
 * Plugins send queries and commands only through the clients generated from declared schemas (root A-22). The SDK's
 * clients take a generated type and nothing else, so what is left to refuse is a type a plugin makes itself.
 *
 * <p>{@link #noHandMadeQueryOrCommandTypes()} refuses it: only the constants classes the contract generator writes,
 * which carry {@code @GeneratedContractConstants}, call {@code CommandType.of}, {@code QueryType.of} and
 * {@code QueryType.optional}. A type made by hand would name a contract no schema generated. The plugin profile runs
 * the rule; when it came in, only the generated constants of brix's platform-tenant-api and samples called the
 * factories, so it lists no known callers (standard-link plan queue item 20, 20a2, D168).</p>
 *
 * @author Brix Architecture Team
 * @since 3.3.0
 */
public final class GeneratedContractClientsRule {

    private static final String COMMAND_TYPE = "io.runtime.sdk.command.CommandType";

    private static final String QUERY_TYPE = "io.runtime.sdk.query.QueryType";

    private static final String GENERATED_CONSTANTS = "io.runtime.sdk.query.GeneratedContractConstants";

    private GeneratedContractClientsRule() {
    }

    /**
     * Refuses hand-made query and command types: a call to, or a method reference of, {@code CommandType.of},
     * {@code QueryType.of} or {@code QueryType.optional} in a class without {@code @GeneratedContractConstants}, the
     * mark the contract generator puts on the constants classes it writes. A class is trusted by that mark only, not
     * by its package: a constants class written by hand in an api package is refused too.
     *
     * @return the rule
     */
    public static ArchRule noHandMadeQueryOrCommandTypes() {
        return noClasses()
                .that().areNotAnnotatedWith(GENERATED_CONSTANTS)
                .should().accessTargetWhere(DescribedPredicate.<JavaAccess<?>>describe(
                        "the target is CommandType.of, QueryType.of or QueryType.optional, called or referenced",
                        GeneratedContractClientsRule::isTypeFactory))
                .because("a plugin takes a query or command type from the owner's generated constants (root A-22, "
                        + "BRX-RS-MESSAGE-009): only the constants classes the contract generator writes, marked "
                        + "@GeneratedContractConstants, call CommandType.of, QueryType.of and QueryType.optional");
    }

    private static boolean isTypeFactory(JavaAccess<?> access) {
        String owner = access.getTargetOwner().getFullName();
        String name = access.getName();
        return (access instanceof JavaMethodCall || access instanceof JavaMethodReference)
                && (COMMAND_TYPE.equals(owner) && "of".equals(name)
                        || QUERY_TYPE.equals(owner) && ("of".equals(name) || "optional".equals(name)));
    }
}
