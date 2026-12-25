/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.database.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import com.zaxxer.hikari.HikariDataSource;

/**
 * A host whose database answers nothing any more, and closes nothing (review of 2026-12-25, finding 5; waits and
 * connections design §3.6, D393), against a real PostgreSQL when BRIX_P0_POSTGRES_URL is set.
 */
class SilentDatabaseTest {

    private final ApplicationContextRunner host = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class, DatabaseAutoConfiguration.class))
        .withPropertyValues("spring.datasource.username=" + System.getenv("BRIX_P0_POSTGRES_USER"),
            "spring.datasource.password=" + System.getenv("BRIX_P0_POSTGRES_PASSWORD"));

    /** Nobody waited for less than for ever. */
    @Test
    void theHostWaitsForAnAnswerForAMinuteUnlessItSaysOtherwise() {
        host.withPropertyValues("spring.datasource.url=" + postgres()).run(context ->
            assertThat(readLimit(context.getBean(HikariDataSource.class))).isEqualTo(60_000));
        host.withPropertyValues("spring.datasource.url=" + postgres(),
                "spring.datasource.hikari.data-source-properties.socketTimeout=90").run(context ->
            assertThat(readLimit(context.getBean(HikariDataSource.class))).isEqualTo(90_000));
    }

    /**
     * The pool asks each of its idle connections whether it still works before it lends one, and an interrupt does not
     * stop it. It was 5 s for each: 25 s, whatever the caller's deadline.
     */
    @Test
    void aCallerWhoseTimeIsUpIsBackAfterASecondForEachIdleConnection() throws Exception {
        try (SilentDatabase database = new SilentDatabase(postgres())) {
            host.withPropertyValues("spring.datasource.url=" + database.url(),
                    "spring.datasource.hikari.minimum-idle=5").run(context -> {
                HikariDataSource pool = context.getBean(HikariDataSource.class);
                readLimit(pool);
                await().atMost(Duration.ofSeconds(30)).until(() -> pool.getHikariPoolMXBean().getIdleConnections() == 5);
                database.fallSilent();
                Thread.sleep(700); // the pool lends one that was used within the last half second without asking

                Duration waited = interruptedAfter(Duration.ofSeconds(2), pool);

                assertThat(waited).isBetween(Duration.ofSeconds(2), Duration.ofSeconds(12));
                database.close();
            });
        }
    }

    @Test
    void whoeverWaitsFailsAndTheHostGoesOnWithoutARestart() throws Exception {
        try (SilentDatabase database = new SilentDatabase(postgres())) {
            host.withPropertyValues("spring.datasource.url=" + database.url(),
                    "spring.datasource.hikari.minimum-idle=2",
                    "spring.datasource.hikari.data-source-properties.socketTimeout=2").run(context -> {
                HikariDataSource pool = context.getBean(HikariDataSource.class);
                try (Connection connection = pool.getConnection(); Statement statement = connection.createStatement()) {
                    statement.execute("SELECT 1");
                    database.fallSilent();
                    long asked = System.nanoTime();

                    assertThatThrownBy(() -> statement.execute("SELECT 2"))
                        .isInstanceOfSatisfying(SQLException.class, failure ->
                            assertThat(failure.getSQLState()).as("a connection failure").startsWith("08"));

                    assertThat(Duration.ofNanos(System.nanoTime() - asked))
                        .isBetween(Duration.ofSeconds(1), Duration.ofSeconds(10));
                }
                database.answerAgain();

                try (Connection connection = pool.getConnection(); Statement statement = connection.createStatement();
                        ResultSet answer = statement.executeQuery("SELECT 3")) {
                    answer.next();
                    assertThat(answer.getInt(1)).isEqualTo(3);
                }
                database.close();
            });
        }
    }

    /** How long a caller waits for a connection it does not get, that its deadline interrupts. */
    private static Duration interruptedAfter(Duration deadline, HikariDataSource pool) throws Exception {
        ExecutorService caller = Executors.newSingleThreadExecutor();
        try {
            long asked = System.nanoTime();
            Future<Duration> answer = caller.submit(() -> {
                assertThatThrownBy(pool::getConnection).isInstanceOf(SQLException.class);
                return Duration.ofNanos(System.nanoTime() - asked);
            });
            Thread.sleep(deadline.toMillis());
            caller.shutdownNow();
            return answer.get(60, TimeUnit.SECONDS);
        } finally {
            caller.shutdownNow();
        }
    }

    private static int readLimit(HikariDataSource pool) throws SQLException {
        try (Connection connection = pool.getConnection()) {
            return connection.getNetworkTimeout();
        }
    }

    private static String postgres() {
        String url = System.getenv("BRIX_P0_POSTGRES_URL");
        assumeTrue(url != null, "BRIX_P0_POSTGRES_URL is not set");
        return url;
    }
}
