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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;

import javax.sql.DataSource;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.zaxxer.hikari.HikariDataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/**
 * The startup checks of the pool's size and of its connections' read limit, and what it keeps for nested work (query
 * design §5.8 items 4 and 6; waits and connections design §3.6).
 */
class ConnectionPoolBudgetTest {

    private static final ConnectionPoolBudget.Demand DEMAND = new ConnectionPoolBudget.Demand(3, 4);

    private final ConnectionAcquisition acquisition = new ConnectionAcquisition();

    @AfterEach
    void close() {
        acquisition.close();
    }

    @Test
    void aPoolForEveryRelayAndMessageInAHandlerAndARequestWithEverythingInsideItIsLargeEnough() {
        // The request: itself, another owner's write, a chain of two queries and an audit record. Of the eight that are
        // left to new work one plugin has half at most and one endpoint a quarter.
        assertEquals(List.of("INFO event=connection_pool.checked size=12 minimum=12 relays=3 consumers=4 messagesAtOnce=4 "
            + "queryChain=2 keptForNestedWork=4 forOnePlugin=4 forOneEndpoint=2"), logged(hikari(12), 2, acquisition));
    }

    @Test
    void howManySubscriptionsThereAreDoesNotMatterAsAHostHandlesOnlySoManyMessagesAtOnce() {
        assertEquals(List.of("INFO event=connection_pool.checked size=20 minimum=15 relays=3 consumers=40 messagesAtOnce=8 "
            + "queryChain=1 keptForNestedWork=3 forOnePlugin=8 forOneEndpoint=4"),
            logged(() -> ConnectionPoolBudget.apply(hikari(20), new ConnectionPoolBudget.Demand(3, 40), 1, acquisition)));
        assertEquals(List.of("INFO event=connection_pool.checked size=20 minimum=7 relays=3 consumers=0 messagesAtOnce=0 "
            + "queryChain=1 keptForNestedWork=3 forOnePlugin=8 forOneEndpoint=4"),
            logged(() -> ConnectionPoolBudget.apply(hikari(20), new ConnectionPoolBudget.Demand(3, 0), 1, acquisition)));
    }

    @Test
    void withoutQueriesAnOwnerStillReadsThroughAContract() {
        assertEquals(List.of("INFO event=connection_pool.checked size=11 minimum=11 relays=3 consumers=4 messagesAtOnce=4 "
            + "queryChain=0 keptForNestedWork=3 forOnePlugin=4 forOneEndpoint=2"), logged(hikari(11), 0, acquisition));
    }

    @Test
    void aSmallerPoolIsReportedAndStillKeepsConnections() {
        assertEquals(List.of("WARN event=connection_pool.too_small size=9 minimum=10 relays=3 consumers=4 messagesAtOnce=3 "
            + "queryChain=0 keptForNestedWork=3 forOnePlugin=3 forOneEndpoint=2 "
            + "reason=requests wait while the relays and handlers are at work"), logged(hikari(9), 0, acquisition));
    }

    @Test
    void aPoolInWhichOneRequestDoesNotFitKeepsNone() {
        assertEquals(List.of("WARN event=connection_pool.too_small size=3 minimum=8 relays=3 consumers=4 messagesAtOnce=1 "
            + "queryChain=0 keptForNestedWork=0 reason=work that holds connections can wait for one until its deadline, and "
            + "one endpoint may have them all"), logged(hikari(3), 0, acquisition));
    }

    @Test
    void aHostWhoseHibernateUsesThePoolItselfKeepsNone() {
        assertEquals(List.of("INFO event=connection_pool.checked size=14 minimum=14 relays=3 consumers=4 messagesAtOnce=7 "
            + "queryChain=0 keptForNestedWork=0"), logged(hikari(14), 0, null));
    }

    @Test
    void aPoolThatDoesNotTellItsSizeIsNotChecked() {
        assertEquals(List.of("WARN event=connection_pool.unknown reason=not a HikariCP pool: work that holds connections can "
            + "wait for one until its deadline, and one endpoint may have them all"),
            logged(new JdbcDataSource(), 0, acquisition));
    }

    @Test
    void whatIsNotKeptIsForWorkThatBegins() {
        assertEquals(17, ConnectionPoolBudget.apply(hikari(20), DEMAND, 0, acquisition), "three are kept");
        assertEquals(20, ConnectionPoolBudget.apply(hikari(20), DEMAND, 0, null), "none is kept");
        assertEquals(3, ConnectionPoolBudget.apply(hikari(3), DEMAND, 0, acquisition), "too small to keep any");
        assertEquals(0, ConnectionPoolBudget.apply(new JdbcDataSource(), DEMAND, 0, acquisition), "nobody knows");
    }

    @Test
    void aConnectionGivenUpWhileATransactionMayStillRunStopsTheHost() throws SQLException {
        DataSource pool = givenUpAfter(59_999, "PostgreSQL");

        String refused = assertThrows(IllegalStateException.class,
            () -> ConnectionPoolBudget.checkReadLimit(pool, Duration.ofSeconds(30))).getMessage();

        assertTrue(refused.contains("given up after 59999 ms") && refused.contains("transaction-timeout=30000 ms"),
            refused);
    }

    @Test
    void aConnectionThatWaitsTwiceTheLongestTransactionIsFine() throws SQLException {
        DataSource pool = givenUpAfter(60_000, "PostgreSQL");

        assertEquals(List.of(), logged(() -> ConnectionPoolBudget.checkReadLimit(pool, Duration.ofSeconds(30))));
    }

    @Test
    void aPostgresqlConnectionThatWaitsForEverIsReported() throws SQLException {
        DataSource network = givenUpAfter(0, "PostgreSQL");
        DataSource embedded = givenUpAfter(0, "H2");

        assertEquals(List.of("WARN event=connection_pool.no_read_limit reason=a thread waits for ever for a database that"
            + " does not answer; set socketTimeout, in seconds, in spring.datasource.hikari.data-source-properties"),
            logged(() -> ConnectionPoolBudget.checkReadLimit(network, Duration.ofSeconds(30))));
        assertEquals(List.of(), logged(() -> ConnectionPoolBudget.checkReadLimit(embedded, Duration.ofSeconds(30))));
    }

    private static DataSource givenUpAfter(int millis, String database) throws SQLException {
        DataSource pool = mock(DataSource.class);
        Connection connection = mock(Connection.class, RETURNS_DEEP_STUBS);
        when(pool.getConnection()).thenReturn(connection);
        when(connection.getNetworkTimeout()).thenReturn(millis);
        when(connection.getMetaData().getDatabaseProductName()).thenReturn(database);
        return pool;
    }

    /** The lines of INFO and above that setting up the pool logs. The pool is not started, its settings are read. */
    private static List<String> logged(DataSource pool, int queryChain, ConnectionAcquisition acquisition) {
        return logged(() -> ConnectionPoolBudget.apply(pool, DEMAND, queryChain, acquisition));
    }

    private static List<String> logged(Runnable check) {
        Logger logger = (Logger) LoggerFactory.getLogger(ConnectionPoolBudget.class);
        Level before = logger.getLevel();
        ListAppender<ILoggingEvent> logged = new ListAppender<>();
        logged.start();
        logger.setLevel(Level.INFO); // the level it inherits depends on which test class ran before
        logger.addAppender(logged);
        try {
            check.run();
            return logged.list.stream().map(line -> line.getLevel() + " " + line.getFormattedMessage()).toList();
        } finally {
            logger.detachAppender(logged);
            logger.setLevel(before);
        }
    }

    private static HikariDataSource hikari(int size) {
        HikariDataSource pool = new HikariDataSource();
        pool.setMaximumPoolSize(size);
        return pool;
    }
}
