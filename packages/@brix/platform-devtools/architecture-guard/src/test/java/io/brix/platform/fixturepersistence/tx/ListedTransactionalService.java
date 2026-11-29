/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.platform.fixturepersistence.tx;

import java.sql.Connection;
import org.springframework.transaction.annotation.Transactional;

/**
 * A platform plugin's class that its module lists for the transaction rule (META-INF/brix/guard/spring-transaction-users.txt
 * of the guard's test resources): that rule lets it through, its nested class too. It also uses JDBC, which the list does
 * not let through.
 */
public final class ListedTransactionalService {

    /** Opens a Spring transaction. */
    @Transactional
    public void save() {
    }

    /**
     * JDBC, refused whatever the transaction list says.
     *
     * @return the type
     */
    public Class<Connection> jdbc() {
        return Connection.class;
    }

    /** A nested class, listed with its outer class. */
    public static final class Inner {

        /** Opens a Spring transaction. */
        @Transactional
        public void save() {
        }
    }
}
