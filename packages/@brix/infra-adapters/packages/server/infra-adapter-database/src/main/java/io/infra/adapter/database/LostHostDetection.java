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
package io.infra.adapter.database;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

/**
 * Has PostgreSQL notice within half a minute that this host is gone, so that the rows its transactions have locked become
 * free for the other hosts (standard-link plan queue item 43, D278).
 *
 * <p>A host that loses its network or its power closes nothing. PostgreSQL then keeps its transactions open, and everybody
 * who needs a row they have locked waits, until TCP gives the connections up: with Linux's own settings after more than two
 * hours while a connection is quiet, and after a quarter of an hour while something sent on it has not arrived. Each new
 * connection therefore asks the database for two things, because neither covers the other's case: to probe a connection
 * that has been quiet for 10 seconds, and to end it when three probes, 5 seconds apart, stay unanswered; and to end one on
 * which something sent has not been taken for 25 seconds. The host's kernel answers the probes, so no connection ends
 * because a transaction, a statement or a migration takes long; only one whose answer the host has stopped reading does,
 * as when the JVM stands still for that long in the middle of a large one.</p>
 */
public final class LostHostDetection {

    private static final Logger log = LoggerFactory.getLogger(LostHostDetection.class);

    private static final String POSTGRESQL = "jdbc:postgresql:";
    private static final String SETTINGS = "SET tcp_keepalives_idle = 10; SET tcp_keepalives_interval = 5;"
        + " SET tcp_keepalives_count = 3; SET tcp_user_timeout = 25000";

    private LostHostDetection() {
    }

    /**
     * Has every connection the pool opens from now on ask for it, when its database is PostgreSQL. What the host itself runs
     * on a new connection comes after it and may set other values.
     *
     * @param pool the settings of a pool, or a pool that has not opened a connection yet
     */
    public static void apply(HikariConfig pool) {
        String url = pool.getJdbcUrl();
        String own = pool.getConnectionInitSql();
        if (url == null || !url.startsWith(POSTGRESQL) || own != null && own.startsWith(SETTINGS)) {
            return;
        }
        if (pool instanceof HikariDataSource started && started.isRunning()) {
            log.warn("event=connection_pool.lost_host_not_detected pool={} reason=the pool was started before its settings"
                + " could be completed, so the database keeps a lost host's locks for as long as TCP does", pool.getPoolName());
            return;
        }
        pool.setConnectionInitSql(own == null || own.isBlank() ? SETTINGS : SETTINGS + "; " + own);
        if (!pool.isAutoCommit()) {
            // Otherwise the settings stay in the connection's first transaction, and its rollback takes them back.
            pool.setIsolateInternalQueries(true);
        }
    }
}
