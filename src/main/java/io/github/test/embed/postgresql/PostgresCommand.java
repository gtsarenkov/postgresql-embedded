package io.github.test.embed.postgresql;

import de.flapdoodle.embed.process.distribution.Distribution;
import de.flapdoodle.embed.process.io.ProcessOutput;
import de.flapdoodle.embed.process.io.StreamProcessor;
import de.flapdoodle.embed.process.runtime.ProcessControl;
import de.flapdoodle.embed.process.types.ProcessConfig;
import de.flapdoodle.embed.process.types.RunningProcess;
import de.flapdoodle.os.CommonOS;
import io.github.test.embed.postgresql.config.PostgresConfig;
import io.github.test.embed.postgresql.config.RuntimeConfig;
import io.github.test.embed.postgresql.ext.SubdirTempDir;
import io.github.test.embed.postgresql.store.PostgresArtifactStore.PreparedBinaries;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.TimeUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Owns one Flapdoodle process, its output readers, working files and binary lease.
 * The server coordinator may replace a pg_ctl launcher's PID with the server PID.
 *
 * @author AI
 */
final class PostgresCommand implements RunningProcess, AutoCloseable {
    private static final Logger logger = LoggerFactory.getLogger (PostgresCommand.class);
    private final PreparedBinaries binaries;
    private final long stopTimeoutMillis;
    private final AtomicBoolean stopped = new AtomicBoolean ();
    private final CountDownLatch outputCompleted = new CountDownLatch (2);
    private final CompletableFuture<Integer> completion = new CompletableFuture<> ();
    private ProcessControl control;
    private ProcessHandle processHandle;
    private Path workingDirectory;
    private Path pidFile;
    private Path passwordFile;
    private Path launchExecutable;
    private Runnable disconnect = () -> {
    };

    private PostgresCommand (PreparedBinaries binaries, long stopTimeoutMillis) {
        this.binaries = binaries;
        this.stopTimeoutMillis = stopTimeoutMillis > 0 ? stopTimeoutMillis : 30_000L;
    }

    static PostgresCommand start (Command command, PostgresConfig config, RuntimeConfig runtime, List<String> arguments, boolean serverLauncher) throws IOException {
        Distribution distribution = Distribution.detectFor (CommonOS.list (), config.version ());
        PreparedBinaries binaries = runtime.artifactStore ().prepare (distribution, command);
        PostgresCommand process = new PostgresCommand (binaries, config.stopTimeoutInMillis ().orElse (30_000L));
        try {
            process.launch (command, config, runtime, distribution, arguments, serverLauncher);
        }
        catch (IOException | RuntimeException e) {
            try {
                process.close ();
            }
            catch (RuntimeException cleanupFailure) {
                e.addSuppressed (cleanupFailure);
            }
            throw e;
        }

        return process;
    }

    private void launch (Command command, PostgresConfig config, RuntimeConfig runtime, Distribution distribution, List<String> arguments, boolean serverLauncher) throws IOException {
        List<String> commandLine = new ArrayList<> ();
        commandLine.add (binaries.fileSet ().executable ().toFile ().getAbsolutePath ());
        if (command == Command.InitDb) {
            if (config.credentials () != null) {
                passwordFile = Files.createTempFile (SubdirTempDir.defaultInstance ().asPath (), "pwfile-", ".tmp");
                Files.writeString (passwordFile, config.credentials ().password (), StandardCharsets.UTF_8);
                commandLine.addAll (List.of ("-A", "password", "-U", config.credentials ().username (), "--pwfile=" + passwordFile.toAbsolutePath ()));
            }
            commandLine.addAll (config.getAdditionalInitDbParams ());
            commandLine.addAll (List.of ("-D", config.storage ().dbDir ().getAbsolutePath ()));
        }
        else if (command != Command.Postgres && command != Command.PgCtl) {
            commandLine.addAll (List.of ("-h", config.net ().host (), "-p", String.valueOf (config.net ().port ())));
            if (command == Command.CreateDb) {
                commandLine.add (config.storage ().dbName ());
            }
        }
        commandLine.addAll (arguments);
        commandLine = runtime.commandLinePostProcessor ().process (distribution, commandLine);
        if (commandLine.isEmpty ()) {
            throw new IOException ("PostgreSQL command line is empty");
        }
        launchExecutable = resolveExecutable (commandLine.get (0));
        workingDirectory = Files.createTempDirectory (SubdirTempDir.defaultInstance ().asPath (), "command-");
        ProcessOutput output = ProcessOutput.builder ()
                                            .output (track (runtime.processOutput ().output ()))
                                            .error (track (runtime.processOutput ().error ()))
                                            .commands (runtime.processOutput ().commands ())
                                            .build ();
        ProcessConfig processConfig = ProcessConfig.defaults ().withDaemonProcess (false).withStopTimeoutInMillis (stopTimeoutMillis);
        RunningProcess.start ((ProcessControl started, ProcessOutput streams, Path processPidFile, long timeout) -> {
            control = started;
            pidFile = processPidFile;
            processHandle = ProcessHandle.of (started.getPid ()).orElse (null);
            disconnect = RunningProcess.connectIOTo (started, streams);
            Thread.ofVirtual ().name ("postgresql-" + command.commandName ()).start (() -> {
                try {
                    int exitCode = started.waitFor ();
                    if (!serverLauncher) {
                        outputCompleted.await (5, TimeUnit.SECONDS);
                    }
                    completion.complete (exitCode);
                }
                catch (InterruptedException e) {
                    Thread.currentThread ().interrupt ();
                    completion.completeExceptionally (e);
                }
            });
            return this;
        }, workingDirectory, launchExecutable, commandLine.subList (1, commandLine.size ()), environment (config), processConfig, output, config.supportConfig ());
    }

    private static Map<String, String> environment (PostgresConfig config) {
        Map<String, String> environment = new HashMap<> (System.getenv ());
        environment.put ("LANG", "en_US.UTF-8");
        environment.put ("LC_ALL", "en_US.UTF-8");
        if (config.credentials () != null) {
            environment.put ("PGUSER", config.credentials ().username ());
            environment.put ("PGPASSWORD", config.credentials ().password ());
        }
        String javaHome = System.getProperty ("java.home");
        environment.put ("PATH", environment.getOrDefault ("PATH", "") + File.pathSeparator + Path.of (javaHome, "bin") + File.pathSeparator + Path.of (javaHome, "jre", "bin"));

        return environment;
    }

    private StreamProcessor track (StreamProcessor delegate) {
        return new StreamProcessor () {
            @Override
            public void process (String block) {
                delegate.process (block);
            }

            @Override
            public void onProcessed () {
                try {
                    delegate.onProcessed ();
                }
                finally {
                    outputCompleted.countDown ();
                }
            }
        };
    }

    private static Path resolveExecutable (String command) throws IOException {
        Path requested = Path.of (command);
        Path resolved = Files.isRegularFile (requested) ? requested.toAbsolutePath () : null;
        if (resolved == null && requested.getNameCount () == 1) {
            String path = System.getenv ().getOrDefault ("PATH", "");
            for (String directory : path.split (java.util.regex.Pattern.quote (File.pathSeparator))) {
                if (resolved == null && !directory.isBlank ()) {
                    Path candidate = Path.of (directory.replace ("\"", ""), command);
                    if (Files.isRegularFile (candidate)) {
                        resolved = candidate;
                    }
                    else if (Files.isRegularFile (Path.of (candidate + ".exe"))) {
                        resolved = Path.of (candidate + ".exe");
                    }
                }
            }
        }
        if (resolved == null) {
            throw new IOException ("Cannot locate PostgreSQL command executable: " + command);
        }

        return resolved;
    }

    boolean isAlive () {
        return processHandle != null && processHandle.isAlive ();
    }

    void afterExit(Runnable action) {
        ProcessHandle handle = processHandle;
        if (handle != null && handle.isAlive()) {
            handle.onExit().thenRun(action);
        } else {
            action.run();
        }
    }

    void serverPid (long pid) {
        processHandle = ProcessHandle.of (pid).orElse (null);
    }

    long pid () {
        return processHandle == null ? -1L : processHandle.pid ();
    }

    long launchPid () {
        return control.getPid ();
    }

    Path launchExecutable () {
        return launchExecutable;
    }

    boolean commandCompleted () {
        return completion.isDone ();
    }

    int waitFor (long timeoutMillis) throws IOException, InterruptedException {
        int result;
        try {
            result = completion.get (timeoutMillis, TimeUnit.MILLISECONDS);
        }
        catch (TimeoutException e) {
            throw new IOException ("PostgreSQL command timed out after " + timeoutMillis + " ms", e);
        }
        catch (ExecutionException e) {
            throw new IOException ("Cannot wait for PostgreSQL command", e.getCause ());
        }

        return result;
    }

    @Override
    public synchronized int stop () {
        int result = 0;
        if (stopped.compareAndSet (false, true)) {
            try {
                if (isAlive ()) {
                    processHandle.destroy ();
                    try {
                        processHandle.onExit ().get (3, TimeUnit.SECONDS);
                    }
                    catch (InterruptedException e) {
                        Thread.currentThread ().interrupt ();
                        processHandle.destroyForcibly ();
                    }
                    catch (ExecutionException | TimeoutException e) {
                        processHandle.destroyForcibly ();
                        try {
                            processHandle.onExit ().get (3, TimeUnit.SECONDS);
                        }
                        catch (InterruptedException interrupted) {
                            Thread.currentThread ().interrupt ();
                        }
                        catch (ExecutionException | TimeoutException failure) {
                            logger.warn ("PostgreSQL process did not exit after termination", failure);
                        }
                    }
                }
                if (control != null) {
                    result = control.stop (stopTimeoutMillis);
                }
            }
            finally {
                try {
                    disconnect.run ();
                    if (passwordFile != null) {
                        Files.deleteIfExists (passwordFile);
                    }
                    if (pidFile != null) {
                        Files.deleteIfExists (pidFile);
                    }
                    if (workingDirectory != null) {
                        Files.deleteIfExists (workingDirectory);
                    }
                }
                catch (IOException e) {
                    logger.warn ("Cannot remove PostgreSQL command files", e);
                }
                finally {
                    binaries.close ();
                }
            }
        }

        return result;
    }

    @Override
    public void close () {
        stop ();
    }
}
