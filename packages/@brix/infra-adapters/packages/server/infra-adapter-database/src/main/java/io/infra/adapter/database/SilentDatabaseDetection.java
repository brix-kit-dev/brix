/*
 * Copyright 2026 Brix Platform Authors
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

import java.util.Properties;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

/**
 * Has this host give a connection up on which PostgreSQL does not answer any more, so that whoever waits for it fails and
 * goes on with another (waits and connections design §3.6, D393). It is the other half of {@link LostHostDetection}.
 *
 * <p>A database that stands still, or a network that swallows what is sent, answers nothing and closes nothing. A
 * statement's time limit does not help: the driver keeps it by asking the database to cancel, and the thread goes on
 * waiting for the answer. So every connection gets:</p>
 * <ul>
 *   <li>TCP's own probes, which find out within 25 seconds that the database's machine or the way to it is gone
 *   ({@link ProbingSocketFactory}). They are all that a migration has, because it may work for a long time without a word.
 *   The kernel of a machine whose database process stands still answers them, so they do not tell that.</li>
 *   <li>60 seconds without any answer, after which the driver closes it and the waiting thread gets an I/O failure. A
 *   statement that works must be able to take that long without a word, so this is twice the longest transaction; the
 *   persistence adapter checks that at start. Migrations take the limit off ({@code FlywayModuleMigrationRunner}).</li>
 *   <li>1 second to answer whether it still works, which the pool asks before it lends a connection that was idle. It asks
 *   one after the other, and an interrupt does not stop it: with 5 seconds each, Hikari's own value, a caller whose time
 *   was long up came back after 25.</li>
 *   <li>2 seconds for the answer to a request to cancel, which is 10 by default and holds up the one thread that cancels
 *   for everybody.</li>
 * </ul>
 */
public final class SilentDatabaseDetection {

    private static final Logger log = LoggerFactory.getLogger(SilentDatabaseDetection.class);

    private static final String POSTGRESQL = "jdbc:postgresql:";
    private static final long HIKARIS_VALIDATION_MILLIS = 5000;
    private static final long VALIDATION_MILLIS = 1000;

    private SilentDatabaseDetection() {
    }

    /**
     * Gives every connection the pool opens from now on these limits, when its database is PostgreSQL. A host may set its
     * own {@code socketTimeout} and {@code cancelSignalTimeout}, in seconds, {@code tcpKeepAlive} and {@code socketFactory},
     * in the pool's data source properties or in the URL, which the driver prefers; and the pool's validation timeout.
     *
     * @param pool the settings of a pool, or a pool that has not opened a connection yet
     */
    public static void apply(HikariConfig pool) {
        String url = pool.getJdbcUrl();
        if (url == null || !url.startsWith(POSTGRESQL)) {
            return;
        }
        if (pool instanceof HikariDataSource started && started.isRunning()) {
            log.warn("event=connection_pool.silent_database_not_detected pool={} reason=the pool was started before its"
                + " settings could be completed, so a thread waits for ever for a database that does not answer",
                pool.getPoolName());
            return;
        }
        Properties driver = pool.getDataSourceProperties();
        driver.putIfAbsent("socketTimeout", "60");
        driver.putIfAbsent("cancelSignalTimeout", "2");
        driver.putIfAbsent("tcpKeepAlive", "true");
        driver.putIfAbsent("socketFactory", ProbingSocketFactory.class.getName());
        if (pool.getValidationTimeout() == HIKARIS_VALIDATION_MILLIS) {
            pool.setValidationTimeout(VALIDATION_MILLIS);
        }
    }
}
