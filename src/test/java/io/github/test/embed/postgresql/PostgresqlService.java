package io.github.test.embed.postgresql;

import de.flapdoodle.embed.process.config.RuntimeConfig;
import de.flapdoodle.embed.process.store.PostgresArtifactStoreBuilder;
import io.github.test.embed.postgresql.config.AbstractPostgresConfig;
import io.github.test.embed.postgresql.config.PostgresConfig;
import io.github.test.embed.postgresql.config.PostgresDownloadConfigBuilder;
import io.github.test.embed.postgresql.config.RuntimeConfigBuilder;

import java.sql.Connection;
import java.sql.DriverManager;

import static io.github.test.embed.postgresql.distribution.PostgreSQLVersion.Main.PRODUCTION;
import static io.github.test.embed.postgresql.util.SocketUtil.findFreePort;
import static java.lang.String.format;
import static java.util.Arrays.asList;

/**
 * @author Ilya Sadykov
 */
public class PostgresqlService {

    private PostgresProcess process;
    private Connection conn;

    public void start() throws Exception {
        RuntimeConfig runtimeConfig = new RuntimeConfigBuilder()
                .defaults(Command.Postgres)
                .artifactStore(new PostgresArtifactStoreBuilder()
                        .defaults(Command.Postgres).build(builder -> builder
                        .downloadConfig(new PostgresDownloadConfigBuilder()
                                .defaultsForCommand(Command.Postgres).build()
                        ).build())
                ).build();
        PostgresStarter<PostgresExecutable, PostgresProcess> runtime = PostgresStarter.getInstance(runtimeConfig);
        final PostgresConfig config = new PostgresConfig(PRODUCTION,
            new AbstractPostgresConfig.Net("localhost", findFreePort()),
            new AbstractPostgresConfig.Storage("test"),
            new AbstractPostgresConfig.Timeout(),
            new AbstractPostgresConfig.Credentials("user", "password"),
            AbstractPostgresConfig.DEFAULT_STOP_TIMEOUT);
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

    Connection getConn() {
        return conn;
    }

    public void stop() throws Exception {
        conn.close();
        process.stop();
    }
}
