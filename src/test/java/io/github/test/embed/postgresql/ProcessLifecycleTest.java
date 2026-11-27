package io.github.test.embed.postgresql;

import io.github.test.embed.postgresql.config.AbstractPostgresConfig;
import io.github.test.embed.postgresql.config.PostgresConfig;
import io.github.test.embed.postgresql.config.RuntimeConfig;
import io.github.test.embed.postgresql.distribution.PostgreSQLVersion;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import org.junit.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static io.github.test.embed.postgresql.util.SocketUtil.findFreePort;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/**
 * @author AI
 */
public class ProcessLifecycleTest {
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder ();

    @Test
    public void existingInstallationStartsAndStopsWithoutDownloadingOrExtraction () throws Exception {
        String configured = System.getProperty ("PG_ROOT");
        assumeTrue (configured != null && !configured.isBlank ());
        Path installation = Path.of (configured).toAbsolutePath ().normalize ();
        Path downloads = temporary.getRoot ().toPath ().resolve ("downloads");
        RuntimeConfig runtime = RuntimeConfig.builder ().binariesDirectory (installation).downloadDirectory (downloads).build ();
        PostgresConfig config = new PostgresConfig (PostgreSQLVersion.Main.PRODUCTION, new AbstractPostgresConfig.Net ("localhost", findFreePort ()), new AbstractPostgresConfig.Storage ("test"),
                                                    new AbstractPostgresConfig.Timeout (15000), new AbstractPostgresConfig.Credentials ("user", "password"), Command.PgCtl,
                                                    AbstractPostgresConfig.DEFAULT_STOP_TIMEOUT);
        config.getAdditionalInitDbParams ().addAll (List.of ("-E", "SQL_ASCII", "--locale=C"));
        long pid;
        try (PostgresProcess server = PostgresProcess.start (config, runtime)) {
            pid = server.getProcessId ();
            assertTrue (server.isProcessReady ());
            Path executable = Path.of (ProcessHandle.of (pid).orElseThrow ().info ().command ().orElseThrow ());
            String name = System.getProperty ("os.name").startsWith ("Windows") ? "postgres.exe" : "postgres";
            assertTrue (Files.isSameFile (installation.resolve ("bin/" + name), executable));
        }
        assertFalse (ProcessHandle.of (pid).map (ProcessHandle::isAlive).orElse (false));
        assertTrue (Files.isDirectory (installation));
        assertFalse (Files.exists (downloads));
    }

    @Test
    public void failedInitdbReleasesTemporaryFiles () throws Exception {
        verifyFailedStartup (true);
    }

    @Test
    public void failedServerStartupReleasesTemporaryFiles () throws Exception {
        verifyFailedStartup (false);
    }

    @Test
    public void failedSecondStartPreservesTheRunningDatabase () throws Exception {
        RuntimeConfig runtime = RuntimeConfig.builder ().build ();
        PostgresConfig config = new PostgresConfig (PostgreSQLVersion.Main.PRODUCTION, new AbstractPostgresConfig.Net ("localhost", findFreePort ()), new AbstractPostgresConfig.Storage ("test"),
                                                    new AbstractPostgresConfig.Timeout (15000), new AbstractPostgresConfig.Credentials ("user", "password"),
                                                    AbstractPostgresConfig.DEFAULT_STOP_TIMEOUT);
        config.getAdditionalInitDbParams ().addAll (List.of ("-E", "SQL_ASCII", "--locale=C"));
        try (PostgresProcess server = PostgresProcess.start (config, runtime)) {
            assertThrows (IOException.class, () -> PostgresProcess.start (config, runtime));
            assertTrue (server.isProcessRunning ());
            assertTrue (Files.exists (config.storage ().dbDir ().toPath ().resolve ("PG_VERSION")));
        }
        assertFalse (Files.exists (config.storage ().dbDir ().toPath ()));
    }

    private void verifyFailedStartup (boolean failInitdb) throws Exception {
        Path binaries = temporary.newFolder ("binaries").toPath ();
        RuntimeConfig runtime = RuntimeConfig.builder ().binariesDirectory (binaries).cacheBinaries (false).build ();
        PostgresConfig config = new PostgresConfig (PostgreSQLVersion.Main.PRODUCTION, new AbstractPostgresConfig.Net ("localhost", findFreePort ()), new AbstractPostgresConfig.Storage ("test"),
                                                    new AbstractPostgresConfig.Timeout (15000), new AbstractPostgresConfig.Credentials ("user", "password"),
                                                    AbstractPostgresConfig.DEFAULT_STOP_TIMEOUT);
        config.getAdditionalInitDbParams ().addAll (List.of ("-E", "SQL_ASCII", "--locale=C"));
        if (failInitdb) {
            config.getAdditionalInitDbParams ().add ("--invalid-initdb-option");
        }
        else {
            config.getAdditionalPostgresParams ().addAll (List.of ("-c", "invalid_postgres_setting=1"));
        }
        assertThrows (IOException.class, () -> PostgresProcess.start (config, runtime));
        assertFalse (Files.exists (config.storage ().dbDir ().toPath ()));
        try (Stream<Path> contents = Files.list (binaries)) {
            assertEquals (0, contents.count ());
        }
    }
}
