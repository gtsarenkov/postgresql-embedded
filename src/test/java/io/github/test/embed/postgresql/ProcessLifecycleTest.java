package io.github.test.embed.postgresql;

import de.flapdoodle.embed.process.distribution.Distribution;
import io.github.test.embed.postgresql.config.AbstractPostgresConfig;
import io.github.test.embed.postgresql.config.PostgresConfig;
import io.github.test.embed.postgresql.config.RuntimeConfig;
import io.github.test.embed.postgresql.distribution.PostgreSQLVersion;
import org.apache.commons.io.FileUtils;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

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

    @Test
    public void concurrentStartCannotClaimDataDirectoryWhileInitdbIsStarting() throws Exception {
        Path directory = temporary.getRoot().toPath().resolve("shared-data");
        PostgresConfig first = configForStorage(new AbstractPostgresConfig.Storage("test", directory.toString(), true));
        Path alternatePath = directory.getParent().resolve(".").resolve(directory.getFileName());
        PostgresConfig second = configForStorage(new AbstractPostgresConfig.Storage("test", alternatePath.toString(), true));
        CountDownLatch readyToInitialize = new CountDownLatch(1);
        CountDownLatch allowInitialization = new CountDownLatch(1);
        RuntimeConfig.Builder builder = RuntimeConfig.builder().commandLinePostProcessor((Distribution distribution, List<String> arguments) -> {
            if (Path.of(arguments.getFirst()).getFileName().toString().startsWith("initdb")) {
                readyToInitialize.countDown();
                try {
                    if (!allowInitialization.await(30, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Timed out waiting for the competing start");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            }
            return arguments;
        });
        String bundled = System.getProperty("PG_ROOT");
        if (bundled != null && !bundled.isBlank()) {
            builder.binariesDirectory(Path.of(bundled));
        }
        RuntimeConfig firstRuntime = builder.build();
        RuntimeConfig secondRuntime = runtimeWithIncompleteInstallation();

        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<Boolean> firstStart = executor.submit(() -> {
                try (PostgresProcess server = PostgresProcess.start(first, firstRuntime)) {
                    return server.isProcessReady() && Files.isRegularFile(directory.resolve("PG_VERSION"));
                }
            });
            try {
                assertTrue("First start did not reach initdb", readyToInitialize.await(60, TimeUnit.SECONDS));
                IOException rejected = assertThrows(IOException.class, () -> PostgresProcess.start(second, secondRuntime));
                assertTrue(rejected.getMessage(), rejected.getMessage().contains("already claims the data directory"));
            } finally {
                allowInitialization.countDown();
            }
            assertTrue(firstStart.get(45, TimeUnit.SECONDS));
        }
        assertFalse(Files.exists(directory));
        IOException next = assertThrows(IOException.class, () -> PostgresProcess.start(second, secondRuntime));
        assertTrue(next.getMessage(), next.getMessage().contains("PostgreSQL installation is incomplete"));
    }

    @Test
    public void failedBinaryPreparationCleansTemporaryStorageAndReleasesTheClaim() throws Exception {
        AbstractPostgresConfig.Storage storage = new AbstractPostgresConfig.Storage("test");
        PostgresConfig config = configForStorage(storage);
        RuntimeConfig runtime = runtimeWithIncompleteInstallation();
        assertTrue(storage.dbDir().isDirectory());
        for (int attempt = 0; attempt < 2; attempt++) {
            IOException failure = assertThrows(IOException.class, () -> PostgresProcess.start(config, runtime));
            assertTrue(failure.getMessage(), failure.getMessage().contains("PostgreSQL installation is incomplete"));
            assertFalse(storage.dbDir().exists());
        }
    }

    private RuntimeConfig runtimeWithIncompleteInstallation() throws IOException {
        Path binaries = temporary.newFolder("incomplete-binaries").toPath();
        Files.writeString(binaries.resolve("keep.txt"), "incomplete installation");

        return RuntimeConfig.builder().binariesDirectory(binaries).build();
    }

    @Test
    public void dataDirectoryCleanupCanBeOverridden() throws Exception {
        RuntimeConfig runtime = RuntimeConfig.builder().binariesDirectory(temporary.newFolder("binaries").toPath()).cacheBinaries(true).build();
        Path configuredData = temporary.getRoot().toPath().resolve("disposable-data");
        AbstractPostgresConfig.Storage disposable = new AbstractPostgresConfig.Storage("test", configuredData.toString(), true);
        verifyDatabaseShutdown(runtime, disposable, false);

        AbstractPostgresConfig.Storage retained = new AbstractPostgresConfig.Storage("test", null, false);
        try {
            verifyDatabaseShutdown(runtime, retained, true);
        } finally {
            FileUtils.deleteDirectory(retained.dbDir());
        }
    }

    @Test
    public void failedStartupPreservesExistingDataWithCleanupEnabled() throws Exception {
        Path dataDirectory = temporary.newFolder("existing-data").toPath();
        Path file = Files.writeString(dataDirectory.resolve("keep.txt"), "existing data");
        RuntimeConfig runtime = RuntimeConfig.builder().commandLinePostProcessor((Distribution distribution, List<String> commandLine) -> {
            throw new IllegalStateException("Simulated startup failure");
        }).build();
        AbstractPostgresConfig.Storage storage = new AbstractPostgresConfig.Storage("test", dataDirectory.toString(), true);
        assertThrows(IllegalStateException.class, () -> PostgresProcess.start(configForStorage(storage), runtime));
        assertEquals("existing data", Files.readString(file));
    }

    private void verifyDatabaseShutdown(RuntimeConfig runtime, AbstractPostgresConfig.Storage storage, boolean retained) throws Exception {
        PostgresConfig config = configForStorage(storage);
        Path dataDirectory = storage.dbDir().toPath();
        assertEquals(!retained, storage.isTmpDir());
        try (PostgresProcess server = PostgresProcess.start(config, runtime)) {
            assertTrue(server.isProcessReady());
            assertTrue(Files.isRegularFile(dataDirectory.resolve("PG_VERSION")));
        }
        assertEquals(retained, Files.exists(dataDirectory));
    }

    private PostgresConfig configForStorage(AbstractPostgresConfig.Storage storage) throws IOException {
        PostgresConfig config = new PostgresConfig(PostgreSQLVersion.Main.PRODUCTION, new AbstractPostgresConfig.Net("localhost", findFreePort()), storage,
                                                   new AbstractPostgresConfig.Timeout(15000), new AbstractPostgresConfig.Credentials("user", "password"),
                                                   AbstractPostgresConfig.DEFAULT_STOP_TIMEOUT);
        config.getAdditionalInitDbParams().addAll(List.of("-E", "SQL_ASCII", "--locale=C"));

        return config;
    }

    private void verifyFailedStartup(boolean failInitdb) throws Exception {
        AtomicReference<Path> binaries = new AtomicReference<>();
        RuntimeConfig runtime = RuntimeConfig.builder().commandLinePostProcessor((Distribution distribution, List<String> commandLine) -> {
            binaries.set(Path.of(commandLine.getFirst()).getParent().getParent());
            return commandLine;
        }).build();
        PostgresConfig config = configForStorage(new AbstractPostgresConfig.Storage("test"));
        if (failInitdb) {
            config.getAdditionalInitDbParams().add("--invalid-initdb-option");
        } else {
            config.getAdditionalPostgresParams().addAll(List.of("-c", "invalid_postgres_setting=1"));
        }
        assertThrows(IOException.class, () -> PostgresProcess.start(config, runtime));
        assertFalse(Files.exists(config.storage().dbDir().toPath()));
        assertNotNull(binaries.get());
        assertFalse(Files.exists(binaries.get()));
    }
}
