package io.github.test.embed.postgresql;

import io.github.test.embed.postgresql.config.AbstractPostgresConfig;
import io.github.test.embed.postgresql.config.PostgresConfig;
import org.junit.After;
import org.junit.Before;

import java.sql.Connection;
import java.sql.DriverManager;

import static io.github.test.embed.postgresql.distribution.PostgreSQLVersion.Main.PRODUCTION;
import static io.github.test.embed.postgresql.util.SocketUtil.findFreePort;
import static java.lang.String.format;
import static java.util.Arrays.asList;

/**
 * @author Ilya Sadykov
 */
public abstract class AbstractPsqlTest {
    protected PostgresProcess process;
    protected Connection conn;

    @Before
    public void setUp() throws Exception {
        PostgresStarter<PostgresExecutable, PostgresProcess> runtime = PostgresStarter.getDefaultInstance();
        final PostgresConfig config = new PostgresConfig(PRODUCTION,
            new AbstractPostgresConfig.Net("localhost", findFreePort()),
            new AbstractPostgresConfig.Storage("test"),
            new AbstractPostgresConfig.Timeout(),
            new AbstractPostgresConfig.Credentials("user", "password"),
            AbstractPostgresConfig.DEFAULT_STOP_TIMEOUT
            );
        config.getAdditionalInitDbParams().addAll(asList(
                "-E", "SQL_ASCII",
                "--locale=C",
                "--lc-collate=C",
                "--lc-ctype=C"
        ));
        PostgresExecutable exec = runtime.prepare(config);
        process = exec.start();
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
        conn.close();
        process.stop();
    }

}
