/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.platform.fixturepersistence.whitelistlisted;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import java.sql.Connection;

/**
 * A platform plugin's entity that its module lists for the whitelist rule
 * (META-INF/brix/guard/persistence-outside-whitelist-users.txt of the guard's test resources): that rule lets it through,
 * its nested class too, the DDL in its mapping included (D207). It also uses JDBC, which the list does not let through.
 */
@Entity
public class ListedLegacyEntity {

    @Id
    @GeneratedValue
    private Long id;

    @Column(name = "payload", columnDefinition = "jsonb")
    private String payload;

    /**
     * JDBC, refused whatever the whitelist list says.
     *
     * @return the type
     */
    public Class<Connection> jdbc() {
        return Connection.class;
    }

    /** A nested class, listed with its outer class. */
    public static final class Inner {

        @Lob
        private String body;
    }
}
