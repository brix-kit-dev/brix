/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.persistence.jpa;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.runtime.orchestrator.persistence.TenantScope;
import io.runtime.sdk.capability.PersistenceCapabilityException;

/** Which tables the statement verifier finds in a statement of an owner's, and whose they are (point 45r-1). */
class StatementTablesTest {

    private TenantTestEnvironment environment;
    private OwnerTenantTables tables;

    @BeforeEach
    void setUp() {
        environment = new TenantTestEnvironment();
        tables = environment.tables;
    }

    @AfterEach
    void tearDown() {
        environment.close();
    }

    @Test
    void aTableOfAnotherOwnersIsRefusedBesideTheOwnersOwn() {
        TenantScopeState state = new TenantScopeState(TenantScope.tenant(1L),
            tables.within(Set.of("p0_doc", "others_table")));

        for (String sql : List.of(
                "select d1_0.id from p0_doc d1_0 where d1_0.tenant_id in (?) and exists(select 1 from others_table o1_0"
                    + " where o1_0.id=d1_0.id)",
                "select d1_0.id from p0_doc d1_0 join others_table o1_0 on o1_0.id=d1_0.id where d1_0.tenant_id in (?)",
                "select d1_0.id from p0_doc d1_0 left join unmapped u1_0 on u1_0.id=d1_0.id where"
                    + " d1_0.tenant_id in (?)")) {
            PersistenceCapabilityException refused = assertThrows(PersistenceCapabilityException.class,
                () -> TenantStatementVerifier.verify(sql, state), sql);
            assertEquals(PersistenceCapabilityException.Code.TENANT_SCOPE_VIOLATION, refused.code(), sql);
        }
    }

    @Test
    void whatIsNoTableIsNotTakenForOne() {
        TenantScopeState state = new TenantScopeState(TenantScope.tenant(1L), tables);

        for (String sql : List.of(
                "select extract(year from d1_0.created_at),trim(both from cast(d1_0.title as varchar)) from p0_doc d1_0"
                    + " where d1_0.tenant_id in (?)",
                "select d1_0.id from p0_doc d1_0 cross join lateral (select 1) x where d1_0.tenant_id in (?)",
                "select d1_0.id from p0_doc d1_0 where d1_0.tenant_id in (?) for update of d1_0 skip locked")) {
            assertDoesNotThrow(() -> TenantStatementVerifier.verify(sql, state), sql);
        }
    }
}
