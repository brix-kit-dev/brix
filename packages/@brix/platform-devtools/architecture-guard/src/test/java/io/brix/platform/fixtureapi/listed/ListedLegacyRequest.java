/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.platform.fixtureapi.listed;

import jakarta.validation.constraints.NotBlank;
import java.sql.Connection;
import org.springframework.data.domain.Page;

/**
 * An api class the guard's test resource lists for the contract rule (META-INF/brix/guard/api-non-contract-users.txt):
 * it and its nested class pass that rule, and only that rule. It also holds a JDBC connection, which the plugin profile's
 * JDBC rule still refuses.
 */
public final class ListedLegacyRequest {

    @NotBlank
    private String name;

    private Connection connection;

    /** A nested class of the listed one. */
    public static final class Inner {

        private Page<String> page;
    }
}
