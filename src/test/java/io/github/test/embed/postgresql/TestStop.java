package io.github.test.embed.postgresql;

import io.github.test.embed.postgresql.config.PostgresConfig;
import io.github.test.embed.postgresql.config.RuntimeConfig;
import io.github.test.embed.postgresql.distribution.PostgreSQLVersion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * @author Ilya Sadykov
 */
public class TestStop {
    private static final Logger LOG = LoggerFactory.getLogger(TestStop.class);

    public static void main(String[] args) throws Exception {
        LOG.info("Starting postgres");
        PostgresProcess process = PostgresProcess.start(new PostgresConfig(PostgreSQLVersion.Main.PRODUCTION,
                "test-db"), RuntimeConfig.builder().build());

        LOG.info("Stopping postgres");
        process.stop();
    }
}
