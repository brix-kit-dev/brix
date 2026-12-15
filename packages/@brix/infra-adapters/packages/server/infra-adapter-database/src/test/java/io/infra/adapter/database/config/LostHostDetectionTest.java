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
package io.infra.adapter.database.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import io.infra.adapter.database.LostHostDetection;

/**
 * The database notices within half a minute that a host is lost (standard-link plan queue item 43, D278). What PostgreSQL
 * is asked for runs against a real one when BRIX_P0_POSTGRES_URL is set.
 */
@ExtendWith(OutputCaptureExtension.class)
class LostHostDetectionTest {

    private static final String ASKED_FOR = "SET tcp_keepalives_idle = 10; SET tcp_keepalives_interval = 5;"
        + " SET tcp_keepalives_count = 3; SET tcp_user_timeout = 25000";
    /** How the server shows them. */
    private static final List<String> SHOWN = List.of("10", "5", "3", "25000");

    private final ApplicationContextRunner host = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class, DatabaseAutoConfiguration.class));

    @Test
    void theHostsOwnStatementComesAfterItAndMaySetOtherValues() {
        HikariConfig pool = pool("jdbc:postgresql://db/brix");
        pool.setConnectionInitSql("SET tcp_user_timeout = 60000");

        LostHostDetection.apply(pool);
        LostHostDetection.apply(pool);

        assertThat(pool.getConnectionInitSql()).isEqualTo(ASKED_FOR + "; SET tcp_user_timeout = 60000");
    }

    @Test
    void anotherDatabaseIsAskedForNothing() {
        HikariConfig pool = pool("jdbc:h2:mem:lost-host");

        LostHostDetection.apply(pool);

        assertThat(pool.getConnectionInitSql()).isNull();
    }

    @Test
    void aPoolThatStartedBeforeIsLeftAsItIsAndReported(CapturedOutput output) {
        // It opens its first connection when somebody asks, so no database is needed to start it.
        HikariConfig settings = pool("jdbc:postgresql://127.0.0.1:1/none");
        settings.setPoolName("started-before");
        settings.setMinimumIdle(0);
        settings.setInitializationFailTimeout(-1);
        try (HikariDataSource started = new HikariDataSource(settings)) {
            LostHostDetection.apply(started);

            assertThat(started.getConnectionInitSql()).isNull();
            assertThat(output).contains("event=connection_pool.lost_host_not_detected pool=started-before");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"spring.datasource.", "brix.infra.database."})
    void whoeverMakesThePoolItsConnectionsAskForIt(String settings, CapturedOutput output) {
        host.withPropertyValues(postgres(settings)).run(context -> {
            assertThat(shown(context.getBean(HikariDataSource.class), false)).isEqualTo(SHOWN);
            assertThat(output).doesNotContain("lost_host_not_detected");
        });
    }

    @Test
    void aRollbackDoesNotTakeItBackFromAPoolWithoutAutoCommit() {
        host.withPropertyValues(postgres("spring.datasource."))
            .withPropertyValues("spring.datasource.hikari.auto-commit=false").run(context ->
                assertThat(shown(context.getBean(HikariDataSource.class), true)).isEqualTo(SHOWN));
    }

    private static HikariConfig pool(String url) {
        HikariConfig pool = new HikariConfig();
        pool.setJdbcUrl(url);
        return pool;
    }

    private static String[] postgres(String settings) {
        String url = System.getenv("BRIX_P0_POSTGRES_URL");
        assumeTrue(url != null, "BRIX_P0_POSTGRES_URL is not set");
        return new String[] {settings + "url=" + url, settings + "username=" + System.getenv("BRIX_P0_POSTGRES_USER"),
            settings + "password=" + System.getenv("BRIX_P0_POSTGRES_PASSWORD")};
    }

    /** What the server says a connection of the pool has, after its first transaction rolled back when asked to. */
    private static List<String> shown(HikariDataSource pool, boolean rollBackFirst) throws SQLException {
        try (Connection connection = pool.getConnection(); Statement statement = connection.createStatement()) {
            if (rollBackFirst) {
                statement.execute("SELECT 1");
                connection.rollback();
            }
            List<String> shown = new ArrayList<>();
            for (String setting : List.of("tcp_keepalives_idle", "tcp_keepalives_interval", "tcp_keepalives_count",
                    "tcp_user_timeout")) {
                try (ResultSet row = statement.executeQuery("SHOW " + setting)) {
                    row.next();
                    shown.add(row.getString(1));
                }
            }
            return shown;
        }
    }
}
