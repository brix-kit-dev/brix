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
package io.infra.adapter.persistence.jpa;

import java.io.Serial;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.hibernate.resource.jdbc.spi.StatementInspector;

import io.runtime.sdk.capability.PersistenceCapabilityException;

/**
 * Last line of the adapter's tenant isolation: checks every SQL statement Hibernate renders and
 * refuses the ones it cannot prove stay inside the owner transaction's tenant scope. It never
 * rewrites SQL.
 *
 * <p>Inside an owner unit of work, each read of a tenant table must carry the tenant filter's
 * predicate on that table's alias, or, while a policy has bound no tenant yet, an equality on
 * the policy's key. Bulk updates and deletes need the tenant predicate too; entity writes by
 * primary key are checked by {@link TenantGuardIntegrator}; {@code insert ... select} into a
 * tenant table is refused. A tenant table the scope does not reach is refused outright.</p>
 *
 * <p>Outside an owner's unit of work every statement is refused, whatever it reads (root
 * BRX-RS-DATA-028, BRX-RS-DATA-040). Inside one a statement on a table that the owner does not map
 * is refused as far as the statement's words tell it: what keeps queries to the owner's entities is
 * the check of every repository at start, and this is the line behind it. The runtime's own records
 * (outbox, inbox, idempotency, audit, task claims) are written with JDBC, which Hibernate and so
 * this verifier do not see.</p>
 */
public final class TenantStatementVerifier implements StatementInspector {

    @Serial
    private static final long serialVersionUID = 1L;

    private static final int CACHE_LIMIT = 20_000;
    private static final Pattern LITERAL = Pattern.compile("'(?:[^']|'')*'");
    private static final Pattern LEADING_COMMENT = Pattern.compile("^\\s*/\\*.*?\\*/\\s*", Pattern.DOTALL);
    private static final Pattern TABLE_REFERENCE = Pattern.compile(
        "\\b(from|join|update|into)\\s+([a-z_][a-z0-9_$]*(?:\\.[a-z_][a-z0-9_$]*)?)(?:\\s+(?:as\\s+)?([a-z_][a-z0-9_$]*))?");
    private static final Set<String> NOT_ALIASES = Set.of(
        "where", "set", "on", "join", "left", "right", "inner", "outer", "cross", "full", "group", "order",
        "having", "limit", "offset", "fetch", "for", "union", "values", "select", "natural", "using", "as",
        "of", "with", "returning", "default", "lateral", "except", "intersect", "window", "nowait", "skip", "wait");

    private final transient ConcurrentMap<String, Boolean> verified = new ConcurrentHashMap<>();

    @Override
    public String inspect(String sql) {
        if (sql == null || sql.isBlank()) {
            return sql;
        }
        OwnerTransactionScope owner = OwnerTransactionScope.current();
        if (owner == null) {
            throw TenantViolations.report(
                TenantViolations.outsideEveryUnitOfWork("a statement"),
                TenantViolations.Reason.OUTSIDE_UNIT_OF_WORK, "sql=" + fingerprint(sql));
        }
        TenantScopeState state = owner.tenancy();
        String cacheKey = signature(state) + '\n' + sql;
        if (verified.containsKey(cacheKey)) {
            return sql;
        }
        verify(sql, state);
        if (verified.size() < CACHE_LIMIT) {
            verified.put(cacheKey, Boolean.TRUE);
        }
        return sql;
    }

    static void verify(String sql, TenantScopeState state) {
        String text = LEADING_COMMENT.matcher(LITERAL.matcher(sql.toLowerCase(Locale.ROOT)).replaceAll("''"))
            .replaceFirst("");
        String kind = firstKeyword(text);
        boolean insertSelect = "insert".equals(kind) && Pattern.compile("\\bselect\\b").matcher(text).find();
        List<Reference> references = references(text);
        try {
            requireOwnTables(references, state);
            verifyOwnerStatement(text, kind, insertSelect, references, state);
        } catch (PersistenceCapabilityException violation) {
            throw TenantViolations.report(violation, TenantViolations.Reason.STATEMENT, "sql=" + fingerprint(sql));
        }
    }

    /**
     * Refuses a statement on a table the owner does not map. Beside a table of the owner's, what follows
     * {@code from} need not be a table, as in {@code extract(year from ...)}: there only a table that another
     * owner maps is refused. What follows {@code join}, {@code update} or {@code into} is one, unless it is a
     * word of the language, as in {@code join lateral} or {@code for update of}.
     */
    private static void requireOwnTables(List<Reference> references, TenantScopeState state) {
        boolean own = references.stream().anyMatch(reference -> state.tables().kindOf(reference.table()).isPresent());
        for (Reference reference : references) {
            String table = OwnerTenantTables.normalize(reference.table());
            if (state.tables().kindOf(table).isPresent()) {
                continue;
            }
            boolean aTable = !"from".equals(reference.keyword()) && !NOT_ALIASES.contains(table);
            if (!own || aTable || state.tables().isAnotherOwners(table)) {
                throw state.violation("statement on " + table + ", which the owner does not map");
            }
        }
    }

    private static void verifyOwnerStatement(
            String text,
            String kind,
            boolean insertSelect,
            List<Reference> references,
            TenantScopeState state) {
        boolean targetSeen = false;
        for (Reference reference : references) {
            String table = OwnerTenantTables.normalize(reference.table());
            boolean target = !targetSeen && isTarget(kind, reference.keyword());
            targetSeen |= target;
            if (!state.tables().isTenantTable(table)) {
                continue;
            }
            if (target) {
                if (!state.mayWrite(table)) {
                    throw state.tenants().isEmpty()
                        ? state.required(kind + " of " + table + " without a bound tenant")
                        : state.violation(kind + " of " + table + " is outside the scope");
                }
                if (insertSelect) {
                    throw state.violation("insert ... select into tenant table " + table);
                }
                if (reference.alias() != null) {
                    requirePredicate(text, reference.alias(), table, state);
                }
                continue;
            }
            if (!state.mayRead(table)) {
                throw state.tenants().isEmpty() && state.policy().isEmpty()
                    ? state.required("read of " + table + " without a bound tenant")
                    : state.violation("read of " + table + " is outside the scope");
            }
            if (reference.alias() == null) {
                throw state.violation("read of " + table + " without an alias cannot be verified");
            }
            requirePredicate(text, reference.alias(), table, state);
        }
        if (references.isEmpty()) {
            for (String table : state.tables().tenantTables()) {
                if (Pattern.compile("\\b" + Pattern.quote(table) + "\\b").matcher(text).find()) {
                    throw state.violation("statement on " + table + " has an unrecognized shape");
                }
            }
        }
    }

    private static void requirePredicate(String text, String alias, String table, TenantScopeState state) {
        Optional<String> key = state.requiredKeyColumn(table);
        String quoted = Pattern.quote(alias);
        Pattern predicate = key
            .map(column -> Pattern.compile("\\b" + quoted + "\\." + Pattern.quote(column) + "\\s*=\\s*\\?"))
            .orElseGet(() -> Pattern.compile("\\b" + quoted + "\\.tenant_id\\s+in\\s*\\("));
        if (!predicate.matcher(text).find()) {
            throw state.violation(key.isPresent()
                ? "read of " + table + " does not match the policy key"
                : "statement on " + table + " lacks the tenant predicate");
        }
    }

    private static boolean isTarget(String kind, String keyword) {
        return ("update".equals(kind) && "update".equals(keyword))
            || ("delete".equals(kind) && "from".equals(keyword))
            || ("insert".equals(kind) && "into".equals(keyword));
    }

    private static String firstKeyword(String text) {
        Matcher matcher = Pattern.compile("^\\s*([a-z]+)").matcher(text);
        return matcher.find() ? matcher.group(1) : "";
    }

    private static List<Reference> references(String text) {
        List<Reference> references = new ArrayList<>();
        Matcher matcher = TABLE_REFERENCE.matcher(text);
        while (matcher.find()) {
            String alias = matcher.group(3);
            references.add(new Reference(
                matcher.group(1), matcher.group(2), alias == null || NOT_ALIASES.contains(alias) ? null : alias));
        }
        return references;
    }

    private static String signature(TenantScopeState state) {
        Map<String, String> parameters = state.safeParameters();
        return parameters.get("owner") + '|' + parameters.get("scope") + '|' + (state.tenants().isEmpty() ? '0' : '1');
    }

    private static String fingerprint(String sql) {
        String compact = sql.replaceAll("\\s+", " ").trim();
        return compact.length() > 160 ? compact.substring(0, 160) + "..." : compact;
    }

    private record Reference(String keyword, String table, String alias) {
    }
}
