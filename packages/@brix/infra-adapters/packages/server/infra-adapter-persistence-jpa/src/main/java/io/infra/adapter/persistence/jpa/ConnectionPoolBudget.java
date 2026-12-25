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

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Optional;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.ClassUtils;

import com.zaxxer.hikari.HikariDataSource;

import io.runtime.orchestrator.event.DeliveryPlaces;

/**
 * Sets up the Host's connection pool at startup: keeps connections of it for work that starts inside other work, warns
 * when it is clearly too small (query design §5.8 items 4 and 6), and refuses one whose connections are given up while a
 * transaction may still run (waits and connections design §3.6).
 *
 * <p>Every relay holds a pooled connection while it works, and so does every message in a handler, of which a host has a
 * limited number at once ({@link DeliveryPlaces}). A request holds up to one for itself, one for another owner's write, one
 * for each query of the longest chain the active manifests declare (or one for a read through a contract) and one for an
 * audit record. A pool with a connection for all of that lets a request in while every relay is at work and every message
 * that may be is in its handler. In a smaller one they wait for each other, but not for ever, as long as one request fits
 * with everything inside it ({@link ConnectionReserve}). Connections are taken lazily (see
 * {@link ConnectionAcquisition}), so an HTTP worker thread holds none until its first statement; the HTTP thread count is
 * therefore not part of the minimum.</p>
 */
public final class ConnectionPoolBudget {

    private static final Logger log = LoggerFactory.getLogger(ConnectionPoolBudget.class);

    private static final boolean HIKARI_PRESENT =
        ClassUtils.isPresent("com.zaxxer.hikari.HikariDataSource", ConnectionPoolBudget.class.getClassLoader());

    private ConnectionPoolBudget() {
    }

    /**
     * The work that holds a pooled connection while it runs.
     *
     * @param relays one per owner outbox
     * @param consumers one per event subscription and per provided command
     */
    public record Demand(int relays, int consumers) {
    }

    /** What the pool lets its users have. */
    private record Limits(int size, Duration timeout) {
    }

    /**
     * Keeps connections of the pool for nested work, unless one request with everything inside it does not fit, and
     * logs how the pool's size compares with the minimum, as a warning when it is smaller.
     *
     * @param pool the Host's data source
     * @param demand the relays and consumers of the active owners
     * @param queryChain the longest chain of queries the active manifests declare, 0 when no plugin consumes one
     * @param acquisition how Hibernate takes connections, or {@code null} when it uses the pool itself
     * @return how many connections work that begins may hold at once, 0 when the pool does not say how many it has
     */
    public static int apply(DataSource pool, Demand demand, int queryChain, ConnectionAcquisition acquisition) {
        Optional<Limits> limits = limits(pool);
        if (limits.isEmpty()) {
            log.warn("event=connection_pool.unknown reason=not a HikariCP pool: work that holds connections can wait for "
                + "one until its deadline, and one endpoint may have them all");
            return 0;
        }
        int size = limits.get().size();
        int kept = 0;
        if (acquisition != null && size >= ConnectionReserve.smallestPool(queryChain)) {
            acquisition.keep(new ConnectionReserve(size, limits.get().timeout(), queryChain));
            kept = ConnectionReserve.leftByNewWork(queryChain);
        }
        int messagesAtOnce = demand.consumers() == 0 ? 0 : DeliveryPlaces.ofHost(size - kept);
        int minimum = demand.relays() + messagesAtOnce + ConnectionReserve.smallestPool(queryChain);
        String comparison = "size=" + size + " minimum=" + minimum + " relays=" + demand.relays() + " consumers="
            + demand.consumers() + " messagesAtOnce=" + messagesAtOnce + " queryChain=" + queryChain
            + " keptForNestedWork=" + kept + (kept == 0 ? "" : " forOnePlugin=" + ConnectionQuotas.forPlugin(size - kept)
                + " forOneEndpoint=" + ConnectionQuotas.forEndpoint(size - kept));
        if (size < minimum) {
            log.warn("event=connection_pool.too_small {} reason={}", comparison, kept > 0
                ? "requests wait while the relays and handlers are at work"
                : "work that holds connections can wait for one until its deadline, and one endpoint may have them all");
        } else {
            log.info("event=connection_pool.checked {}", comparison);
        }
        return size - kept;
    }

    /**
     * Refuses connections that end after a silence shorter than twice the longest transaction: a statement that works, and
     * says nothing until it is done, would be cut off. A connection without such a limit is only reported: whoever waits
     * for a database that has stopped answering waits for ever.
     *
     * @param pool the Host's data source
     * @param longestTransaction the time limit of the owners' transactions
     * @throws IllegalStateException when the connections' read limit is too short
     */
    public static void checkReadLimit(DataSource pool, Duration longestTransaction) {
        long limit;
        String database;
        try (Connection connection = pool.getConnection()) {
            limit = connection.getNetworkTimeout();
            database = connection.getMetaData().getDatabaseProductName();
        } catch (SQLException failure) {
            throw new IllegalStateException("The Host's database did not give a connection to check its read limit with",
                failure);
        }
        if (limit > 0 && limit < longestTransaction.toMillis() * 2) {
            throw new IllegalStateException("A connection of the Host's pool is given up after " + limit + " ms without an"
                + " answer, which must be at least twice the longest transaction, brix.persistence.transaction-timeout="
                + longestTransaction.toMillis() + " ms: shorten that, or set a longer socketTimeout, in seconds, in"
                + " spring.datasource.hikari.data-source-properties");
        }
        if (limit == 0 && "PostgreSQL".equals(database)) {
            log.warn("event=connection_pool.no_read_limit reason=a thread waits for ever for a database that does not"
                + " answer; set socketTimeout, in seconds, in spring.datasource.hikari.data-source-properties");
        }
    }

    private static Optional<Limits> limits(DataSource pool) {
        return HIKARI_PRESENT ? HikariPools.limits(pool) : Optional.empty();
    }

    /** Kept apart so that this class loads without HikariCP on the class path. */
    private static final class HikariPools {

        static Optional<Limits> limits(DataSource pool) {
            try {
                if (pool.isWrapperFor(HikariDataSource.class)) {
                    HikariDataSource hikari = pool.unwrap(HikariDataSource.class);
                    return Optional.of(new Limits(hikari.getMaximumPoolSize(),
                        Duration.ofMillis(hikari.getConnectionTimeout())));
                }
            } catch (SQLException failure) {
                log.debug("event=connection_pool.unknown reason=unwrap-failed", failure);
            }
            return Optional.empty();
        }
    }
}
