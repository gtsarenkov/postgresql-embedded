package io.github.test.embed.postgresql;

import de.flapdoodle.embed.process.distribution.Distribution;
import de.flapdoodle.embed.process.types.RunningProcess;
import de.flapdoodle.os.CommonOS;
import io.github.test.embed.postgresql.config.PostgresConfig;
import io.github.test.embed.postgresql.config.RuntimeConfig;
import io.github.test.embed.postgresql.store.PostgresArtifactStore.PreparedBinaries;
import org.apache.commons.io.FileUtils;
import org.apache.commons.lang3.ArrayUtils;
import org.slf4j.Logger;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import static io.github.test.embed.postgresql.Command.*;
import static java.util.Arrays.asList;
import static org.slf4j.LoggerFactory.getLogger;

/**
 * postgres process
 */
public final class PostgresProcess implements RunningProcess, AutoCloseable {
    private static final int DEFAULT_CMD_TIMEOUT = 20000;
    private static final Logger logger = getLogger (PostgresProcess.class);
    private static final Set<Path> claimedDataDirectories = ConcurrentHashMap.newKeySet();
    private final RuntimeConfig runtimeConfig;
    private final PostgresConfig config;
    private final Path dataDirectoryKey;
    private PostgresCommand process;
    private Thread shutdownHook;
    private boolean stopped;
    private boolean ownsDataDirectory;
    private volatile boolean processReady;

    private PostgresProcess(PostgresConfig config, RuntimeConfig runtimeConfig, Path dataDirectoryKey) {
        this.config = config;
        this.runtimeConfig = runtimeConfig;
        this.dataDirectoryKey = dataDirectoryKey;
    }

    // @author AI
    public static PostgresProcess start(PostgresConfig config, RuntimeConfig runtime) throws IOException {
        Path dataDirectoryKey = config.storage().dbDir().toPath().toAbsolutePath().normalize();
        PostgresProcess server = new PostgresProcess(config, runtime, dataDirectoryKey);
        if (!claimedDataDirectories.add(dataDirectoryKey)) {
            throw new IOException("A PostgreSQL instance in this JVM already claims the data directory: " + dataDirectoryKey);
        }
        try {
            Command command = "pg_ctl".equals(config.supportConfig().name()) ? PgCtl : Postgres;
            Distribution distribution = Distribution.detectFor(CommonOS.list(), config.version());
            try (PreparedBinaries startupBinaries = runtime.artifactStore().prepare(distribution, command)) {
                server.initialize();
                server.process = PostgresCommand.start(command, config, runtime, server.serverArguments(), true);
                server.awaitReady();
                server.ownsDataDirectory = true;
                if (runtime.isDaemonProcess()) {
                    server.shutdownHook = new Thread(server::stop, "postgresql-shutdown");
                    Runtime.getRuntime().addShutdownHook(server.shutdownHook);
                }
            }
        } catch (IOException | RuntimeException | Error e) {
            try {
                server.stop();
            } catch (RuntimeException | Error cleanupFailure) {
                e.addSuppressed(cleanupFailure);
            }
            throw e;
        }

        return server;
    }

    // @author AI
    public PostgresConfig getConfig () {
        return config;
    }

    // @author AI
    public boolean isProcessRunning () {
        return process != null && process.isAlive ();
    }

    // @author AI
    public long getProcessId () {
        return process == null ? -1 : process.pid ();
    }

    private static void runCmd (PostgresConfig config, RuntimeConfig runtime, Command command, String... args) {
        try {
            runCommand (config, runtime, command, Math.max (DEFAULT_CMD_TIMEOUT, config.timeout ().startupTimeout ()), args);
        }
        catch (IOException e) {
            throw new UncheckedIOException ("Failed to run PostgreSQL command " + command.commandName (), e);
        }
    }

    // @author AI
    private static void runCommand (PostgresConfig config, RuntimeConfig runtime, Command command, long timeoutMillis, String... args) throws IOException {
        try (PostgresCommand process = PostgresCommand.start (command, config, runtime, List.of (args), false)) {
            int exitCode = process.waitFor (timeoutMillis);
            if (exitCode != 0) {
                throw new IOException ("PostgreSQL command " + command.commandName () + " failed with exit code " + exitCode);
            }
        }
        catch (InterruptedException e) {
            Thread.currentThread ().interrupt ();
            throw new IOException ("PostgreSQL command interrupted: " + command.commandName (), e);
        }
    }

    @Override
    public synchronized int stop () {
        int exitCode = 0;
        if (!stopped) {
            stopped = true;
            processReady = false;
            try {
                if (isProcessRunning ()) {
                    try {
                        long timeout = config.stopTimeoutInMillis ().orElse (30_000L);
                        runCommand (config, runtimeConfig, PgCtl, timeout > 0 ? timeout : 30_000L, "-D", config.storage ().dbDir ().getAbsolutePath (), "-w", "stop", "-m", "fast");
                    }
                    catch (IOException e) {
                        logger.warn ("Cannot stop PostgreSQL with pg_ctl; terminating the server process", e);
                    }
                }
            }
            finally {
                try {
                    if (process != null) {
                        exitCode = process.stop ();
                    }
                } finally {
                    try {
                        if (process == null) {
                            cleanAndReleaseDataDirectory();
                        } else {
                            process.afterExit(this::cleanAndReleaseDataDirectory);
                        }
                    } finally {
                        if (shutdownHook != null && Thread.currentThread() != shutdownHook) {
                            try {
                                Runtime.getRuntime().removeShutdownHook(shutdownHook);
                            } catch (IllegalStateException e) {
                                // Shutdown has already started.
                            }
                        }
                    }
                }
            }
        }

        return exitCode;
    }

    // @author AI
    @Override
    public void close () {
        stop ();
    }

    private void initialize() throws IOException {
        Path databaseDirectory = getConfig().storage().dbDir().toPath();
        if (Files.exists(databaseDirectory)) {
            if (hasRunningPostmaster(databaseDirectory)) {
                throw new IOException("A PostgreSQL process already owns the database directory");
            }
            boolean empty;
            try (java.util.stream.Stream<Path> contents = Files.list(databaseDirectory)) {
                empty = contents.findAny().isEmpty();
            }
            if (empty) {
                Files.delete(databaseDirectory);
            }
        }
        // Preserve a pre-existing cluster if startup fails before the server is ready.
        if (!Files.exists(databaseDirectory)) {
            ownsDataDirectory = true;
            runCommand(getConfig(), runtimeConfig, InitDb, getConfig().timeout().startupTimeout());
        }
    }

    private List<String> serverArguments () {
        List<String> arguments = new ArrayList<> ();
        switch (config.supportConfig ().name ()) {
            case "postgres":
                arguments.addAll (asList ("-p", String.valueOf (config.net ().port ()), "-h", config.net ().host (), "-D", config.storage ().dbDir ().getAbsolutePath ()));
                arguments.addAll (config.getAdditionalPostgresParams ());
                break;
            case "pg_ctl":
                arguments.addAll (asList ("-o", String.format ("-p %s -h %s %s", config.net ().port (), config.net ().host (), String.join (" ", config.getAdditionalPostgresParams ())), "-D",
                                          config.storage ().dbDir ().getAbsolutePath (), "-w", "start"));
                break;
            default:
                throw new IllegalArgumentException ("Unknown PostgreSQL command: " + config.supportConfig ().name ());
        }

        return arguments;
    }

    private void cleanDataDirectory() {
        if (config.storage().isTmpDir()) {
            Path directory = config.storage().dbDir().toPath();
            try {
                if (ownsDataDirectory) {
                    if (!hasRunningPostmaster(directory)) {
                        FileUtils.deleteDirectory(directory.toFile());
                    }
                } else if (Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
                    try {
                        Files.deleteIfExists(directory);
                    } catch (DirectoryNotEmptyException ignored) {
                        // Failed startup may remove an unused empty directory, never an existing cluster.
                    }
                }
            } catch (IOException e) {
                logger.warn("Could not delete PostgreSQL data directory", e);
            }
        }
    }

    // @author AI
    private void cleanAndReleaseDataDirectory() {
        try {
            cleanDataDirectory();
        } finally {
            claimedDataDirectories.remove(dataDirectoryKey);
        }
    }

    // @author AI
    private static boolean hasRunningPostmaster(Path directory) throws IOException {
        Path pidFile = directory.resolve("postmaster.pid");
        long pid = Files.isRegularFile(pidFile) ? readPostgresPid(pidFile) : -1;

        return pid > 0 && ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
    }

    private void awaitReady () throws IOException {
        long timeout = getConfig ().timeout ().startupTimeout ();
        long deadline = System.nanoTime () + TimeUnit.MILLISECONDS.toNanos (timeout);
        boolean detached = "pg_ctl".equals (getConfig ().supportConfig ().name ()) || process.launchExecutable ().getFileName ().toString ().equalsIgnoreCase ("runas.exe");
        try {
            Path postgresPid = getConfig ().storage ().dbDir ().toPath ().resolve ("postmaster.pid");
            boolean pidFound = false;
            while (!pidFound && System.nanoTime () < deadline) {
                if (Files.isRegularFile (postgresPid)) {
                    long pid = readPostgresPid (postgresPid);
                    if (pid > 0 && (detached || pid == process.launchPid ())) {
                        process.serverPid (pid);
                        pidFound = isProcessRunning ();
                    }
                }
                if (!pidFound) {
                    if (process.commandCompleted () && (!detached || process.waitFor (1) != 0)) {
                        throw new IOException ("PostgreSQL exited before writing its PID file");
                    }
                    Thread.sleep (50);
                }
            }
            if (!pidFound) {
                throw new IOException ("PostgreSQL did not write its PID file before the startup timeout");
            }
            // Track the server before waiting for pg_ctl, so startup timeouts also stop the server.
            long remaining = Math.max (1, TimeUnit.NANOSECONDS.toMillis (deadline - System.nanoTime ()));
            if (detached && process.waitFor (remaining) != 0) {
                throw new IOException ("PostgreSQL launcher failed");
            }
            waitForDatabase (deadline);
            processReady = true;
        }
        catch (InterruptedException e) {
            Thread.currentThread ().interrupt ();
            throw new IOException ("PostgreSQL startup interrupted", e);
        }
    }

    // @author AI
    private static long readPostgresPid (Path pidFile) throws IOException {
        long pid = -1;
        List<String> lines = Files.readAllLines (pidFile);
        if (!lines.isEmpty ()) {
            try {
                pid = Long.parseLong (lines.get (0).trim ());
            }
            catch (NumberFormatException e) {
                // PostgreSQL may still be writing the file.
            }
        }

        return pid;
    }

    // @author AI
    private void waitForDatabase (long deadline) throws IOException, InterruptedException {
        PostgresConfig config = getConfig ();
        Properties properties = new Properties ();
        properties.setProperty ("connectTimeout", "1");
        properties.setProperty ("socketTimeout", "1");
        if (config.credentials () != null) {
            properties.setProperty ("user", config.credentials ().username ());
            properties.setProperty ("password", config.credentials ().password ());
        }
        String url = String.format ("jdbc:postgresql://%s:%s/postgres", config.net ().host (), config.net ().port ());
        SQLException lastFailure = null;
        boolean ready = false;
        boolean databaseExists = false;
        while (!ready && System.nanoTime () < deadline && isProcessRunning ()) {
            try (Connection connection = DriverManager.getConnection (url, properties); PreparedStatement statement = connection.prepareStatement ("SELECT 1 FROM pg_database WHERE datname = ?")) {
                statement.setString (1, config.storage ().dbName ());
                try (ResultSet result = statement.executeQuery ()) {
                    databaseExists = result.next ();
                    ready = true;
                }
            }
            catch (SQLException e) {
                lastFailure = e;
                Thread.sleep (50);
            }
        }
        if (!ready) {
            throw new IOException ("PostgreSQL did not become ready before the startup timeout", lastFailure);
        }
        if (!databaseExists) {
            long remaining = Math.max (1, TimeUnit.NANOSECONDS.toMillis (deadline - System.nanoTime ()));
            runCommand (config, runtimeConfig, CreateDb, remaining);
        }
    }

    /**
     * Import into database from file
     *
     * @param file The file to import into database
     */
    public void importFromFile (File file) {
        importFromFileWithArgs (file);
    }

    /**
     * Import into database from file with additional args
     *
     * @param file    file to import
     * @param cliArgs additional arguments for psql (be sure to separate args from their values)
     */
    public void importFromFileWithArgs (File file, String... cliArgs) {
        if (file.exists ()) {
            String[] args = { "-U",
                              getConfig ().credentials ().username (),
                              "-d",
                              getConfig ().storage ().dbName (),
                              "-h",
                              getConfig ().net ().host (),
                              "-p",
                              String.valueOf (getConfig ().net ().port ()),
                              "-f",
                              file.getAbsolutePath ()
            };
            if (cliArgs != null && cliArgs.length != 0) {
                args = ArrayUtils.addAll (args, cliArgs);
            }
            runCmd (getConfig (), runtimeConfig, Psql, args);
        }
    }

    /**
     * Import into database from file with additional args
     *
     * @param file    file to restore
     * @param cliArgs additional arguments for psql (be sure to separate args from their values)
     */
    public void restoreFromFile (File file, String... cliArgs) {
        if (file.exists ()) {
            String[] args = { "-U",
                              getConfig ().credentials ().username (),
                              "-d",
                              getConfig ().storage ().dbName (),
                              "-h",
                              getConfig ().net ().host (),
                              "-p",
                              String.valueOf (getConfig ().net ().port ()),
                              file.getAbsolutePath ()
            };
            if (cliArgs != null && cliArgs.length != 0) {
                args = ArrayUtils.addAll (args, cliArgs);
            }
            runCmd (getConfig (), runtimeConfig, PgRestore, args);
        }
    }

    public void exportToFile (File file) {
        runCmd (getConfig (), runtimeConfig, PgDump, "-U", getConfig ().credentials ().username (), "-d", getConfig ().storage ().dbName (), "-h", getConfig ().net ().host (), "-p",
                String.valueOf (getConfig ().net ().port ()), "-f", file.getAbsolutePath ());
    }

    public void exportSchemeToFile (File file) {
        runCmd (getConfig (), runtimeConfig, PgDump, "-U", getConfig ().credentials ().username (), "-d", getConfig ().storage ().dbName (), "-h", getConfig ().net ().host (), "-p",
                String.valueOf (getConfig ().net ().port ()), "-f", file.getAbsolutePath (), "-s");
    }

    public void exportDataToFile (File file) {
        runCmd (getConfig (), runtimeConfig, PgDump, "-U", getConfig ().credentials ().username (), "-d", getConfig ().storage ().dbName (), "-h", getConfig ().net ().host (), "-p",
                String.valueOf (getConfig ().net ().port ()), "-f", file.getAbsolutePath (), "-a");
    }

    public boolean isProcessReady () {
        return processReady;
    }

}
