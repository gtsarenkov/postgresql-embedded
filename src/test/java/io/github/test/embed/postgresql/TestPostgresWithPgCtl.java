package io.github.test.embed.postgresql;

import io.github.test.embed.postgresql.config.AbstractPostgresConfig;
import io.github.test.embed.postgresql.config.PostgresConfig;
import io.github.test.embed.postgresql.config.RuntimeConfig;
import io.github.test.embed.postgresql.distribution.PostgreSQLVersion;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;

import static io.github.test.embed.postgresql.util.SocketUtil.findFreePort;
import static java.lang.String.format;
import static java.util.Arrays.asList;
import static org.hamcrest.core.Is.is;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.junit.Assert.assertThat;

public class TestPostgresWithPgCtl {

    private PostgresProcess process;
    private Connection conn;

    @Before
    public void setUp() throws Exception {
        RuntimeConfig runtimeConfig = RuntimeConfig.builder().build();
        final PostgresConfig config = new PostgresConfig(PostgreSQLVersion.Main.PRODUCTION,
            new AbstractPostgresConfig.Net("localhost", findFreePort()),
            new AbstractPostgresConfig.Storage("test"),
            new AbstractPostgresConfig.Timeout(),
            new AbstractPostgresConfig.Credentials("user", "password"), Command.PgCtl,
            AbstractPostgresConfig.DEFAULT_STOP_TIMEOUT);
        config.getAdditionalInitDbParams().addAll(asList(
                "-E", "SQL_ASCII",
                "--locale=C",
                "--lc-collate=C",
                "--lc-ctype=C"
        ));
        config.getAdditionalPostgresParams().addAll(asList("-c", "log_line_prefix=\"\"%m [%v]\"\"", "-c", "max_connections=23"));
        process = PostgresProcess.start(config, runtimeConfig);
        String url = format("jdbc:postgresql://%s:%s/%s?user=%s&password=%s",
                config.net().host(),
                config.net().port(),
                config.storage().dbName(),
                config.credentials().username(),
                config.credentials().password()
        );
        conn = DriverManager.getConnection(url);
    }

    @After
    public void tearDown() throws Exception {
        if (conn != null) conn.close();
        if (process != null) {
            long serverPid = process.getProcessId();
            process.stop();
            org.junit.Assert.assertFalse(ProcessHandle.of(serverPid).map(ProcessHandle::isAlive).orElse(false));
        }
    }

    @Test
    public void testPostgres() throws Exception {
        assertThat(conn, not(nullValue()));
        try (java.sql.ResultSet settings = conn.createStatement().executeQuery("SHOW log_line_prefix")) {
            org.junit.Assert.assertTrue(settings.next());
            org.junit.Assert.assertEquals("%m [%v]", settings.getString(1));
        }
        assertThat(conn.createStatement().execute("CREATE TABLE films (code char(5));"), is(false));
        assertThat(conn.createStatement().execute("INSERT INTO films VALUES ('movie');"), is(false));
        final Statement statement = conn.createStatement();
        assertThat(statement.execute("SELECT * FROM films;"), is(true));
        assertThat(statement.getResultSet().next(), is(true));
        assertThat(statement.getResultSet().getString("code"), is("movie"));
    }

}
