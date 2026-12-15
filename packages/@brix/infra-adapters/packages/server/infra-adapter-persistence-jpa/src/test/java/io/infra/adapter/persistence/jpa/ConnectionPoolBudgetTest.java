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
 * The startup check of the pool's size, and what it keeps for nested work (query design §5.8 items 4 and 6).
 */
class ConnectionPoolBudgetTest {

    private static final ConnectionPoolBudget.Demand DEMAND = new ConnectionPoolBudget.Demand(3, 4);

    private final ConnectionAcquisition acquisition = new ConnectionAcquisition();

    @AfterEach
    void close() {
        acquisition.close();
    }

    @Test
    void aPoolForEveryRelayAndConsumerAndARequestWithEverythingInsideItIsLargeEnough() {
        // The request: itself, another owner's write, a chain of two queries and an audit record.
        assertEquals(List.of("INFO event=connection_pool.checked size=12 minimum=12 relays=3 consumers=4 queryChain=2 "
            + "keptForNestedWork=4"), logged(hikari(12), 2, acquisition));
    }

    @Test
    void withoutQueriesAnOwnerStillReadsThroughAContract() {
        assertEquals(List.of("INFO event=connection_pool.checked size=11 minimum=11 relays=3 consumers=4 queryChain=0 "
            + "keptForNestedWork=3"), logged(hikari(11), 0, acquisition));
    }

    @Test
    void aSmallerPoolIsReportedAndStillKeepsConnections() {
        assertEquals(List.of("WARN event=connection_pool.too_small size=10 minimum=11 relays=3 consumers=4 queryChain=0 "
            + "keptForNestedWork=3 reason=requests wait while the relays and consumers are at work"),
            logged(hikari(10), 0, acquisition));
    }

    @Test
    void aPoolInWhichOneRequestDoesNotFitKeepsNone() {
        assertEquals(List.of("WARN event=connection_pool.too_small size=3 minimum=11 relays=3 consumers=4 queryChain=0 "
            + "keptForNestedWork=0 reason=work that holds connections can wait for one until its deadline"),
            logged(hikari(3), 0, acquisition));
    }

    @Test
    void aHostWhoseHibernateUsesThePoolItselfKeepsNone() {
        assertEquals(List.of("INFO event=connection_pool.checked size=11 minimum=11 relays=3 consumers=4 queryChain=0 "
            + "keptForNestedWork=0"), logged(hikari(11), 0, null));
    }

    @Test
    void aPoolThatDoesNotTellItsSizeIsNotChecked() {
        assertEquals(List.of(), logged(new JdbcDataSource(), 0, acquisition));
    }

    /** The lines of INFO and above that setting up the pool logs. The pool is not started, its settings are read. */
    private static List<String> logged(DataSource pool, int queryChain, ConnectionAcquisition acquisition) {
        Logger logger = (Logger) LoggerFactory.getLogger(ConnectionPoolBudget.class);
        Level before = logger.getLevel();
        ListAppender<ILoggingEvent> logged = new ListAppender<>();
        logged.start();
        logger.setLevel(Level.INFO); // the level it inherits depends on which test class ran before
        logger.addAppender(logged);
        try {
            ConnectionPoolBudget.apply(pool, DEMAND, queryChain, acquisition);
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
