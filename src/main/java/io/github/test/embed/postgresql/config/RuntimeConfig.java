package io.github.test.embed.postgresql.config;

import de.flapdoodle.embed.process.config.DownloadConfig;
import de.flapdoodle.embed.process.io.ProcessOutput;
import de.flapdoodle.embed.process.io.progress.ProgressListener;
import de.flapdoodle.embed.process.io.progress.StandardConsoleProgressListener;
import de.flapdoodle.embed.process.runtime.CommandLinePostProcessor;
import io.github.test.embed.postgresql.store.PostgresArtifactStore;

import java.nio.file.Path;
import java.util.Objects;

/**
 * PostgreSQL runtime settings kept independent of Flapdoodle's process lifecycle.
 * Command runtimes share their artifact store with the server they manage.
 *
 * @author AI
 */
public final class RuntimeConfig {
    private final ProcessOutput processOutput;
    private final CommandLinePostProcessor commandLinePostProcessor;
    private final boolean daemonProcess;
    private final PostgresArtifactStore artifactStore;

    private RuntimeConfig (ProcessOutput processOutput, CommandLinePostProcessor commandLinePostProcessor, boolean daemonProcess, PostgresArtifactStore artifactStore) {
        this.processOutput = Objects.requireNonNull (processOutput);
        this.commandLinePostProcessor = Objects.requireNonNull (commandLinePostProcessor);
        this.daemonProcess = daemonProcess;
        this.artifactStore = Objects.requireNonNull (artifactStore);
    }

    public ProcessOutput processOutput () {
        return processOutput;
    }

    public CommandLinePostProcessor commandLinePostProcessor () {
        return commandLinePostProcessor;
    }

    public boolean isDaemonProcess () {
        return daemonProcess;
    }

    public PostgresArtifactStore artifactStore () {
        return artifactStore;
    }

    public static Builder builder () {
        return new Builder ();
    }

    public static final class Builder {
        private ProcessOutput processOutput = ProcessOutput.namedConsole ("postgres");
        private CommandLinePostProcessor commandLinePostProcessor = (distribution, arguments) -> arguments;
        private boolean daemonProcess;
        private Path binariesDirectory;
        private Path downloadDirectory;
        private DownloadConfig downloadConfig = DownloadConfig.defaults ();
        private ProgressListener progressListener = new StandardConsoleProgressListener ();
        private boolean cacheBinaries;

        public Builder processOutput (ProcessOutput value) {
            processOutput = Objects.requireNonNull (value);
            return this;
        }

        public Builder commandLinePostProcessor (CommandLinePostProcessor value) {
            commandLinePostProcessor = Objects.requireNonNull (value);
            return this;
        }

        public Builder isDaemonProcess (boolean value) {
            daemonProcess = value;
            return this;
        }

        /**
         * Sets the PostgreSQL installation root containing bin, lib and share.
         * The same root is used when unpacking an archive or reusing a complete installation.
         * A pre-existing installation is always preserved.
         */
        public Builder binariesDirectory(Path value) {
            binariesDirectory = Objects.requireNonNull(value).toAbsolutePath().normalize();
            return this;
        }

        /**
         * Sets the directory for downloaded archives. The default is in the temporary workspace.
         */
        public Builder downloadDirectory(Path value) {
            downloadDirectory = Objects.requireNonNull(value).toAbsolutePath().normalize();
            return this;
        }

        public Builder downloadConfig (DownloadConfig value) {
            downloadConfig = Objects.requireNonNull (value);
            return this;
        }

        public Builder progressListener (ProgressListener value) {
            progressListener = Objects.requireNonNull (value);
            return this;
        }

        /**
         * Retains newly unpacked binaries after the last command releases them.
         */
        public Builder cacheBinaries(boolean value) {
            cacheBinaries = value;
            return this;
        }

        public RuntimeConfig build () {
            PostgresArtifactStore store = new PostgresArtifactStore (downloadDirectory, binariesDirectory, downloadConfig, progressListener, cacheBinaries);

            return new RuntimeConfig (processOutput, commandLinePostProcessor, daemonProcess, store);
        }
    }
}
