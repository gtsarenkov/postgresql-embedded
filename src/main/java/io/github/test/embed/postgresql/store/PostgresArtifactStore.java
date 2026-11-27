package io.github.test.embed.postgresql.store;

import de.flapdoodle.commons.net.ProxyFactory;
import de.flapdoodle.embed.process.archives.ExtractedFileSet;
import de.flapdoodle.embed.process.config.DownloadConfig;
import de.flapdoodle.embed.process.config.store.Package;
import de.flapdoodle.embed.process.distribution.Distribution;
import de.flapdoodle.embed.process.io.progress.ProgressListener;
import de.flapdoodle.embed.process.net.DownloadToPath;
import de.flapdoodle.embed.process.net.UrlStreams;
import de.flapdoodle.embed.process.store.DownloadCache;
import de.flapdoodle.embed.process.store.LocalDownloadCache;
import de.flapdoodle.os.CommonOS;
import io.github.test.embed.postgresql.Command;
import io.github.test.embed.postgresql.PackagePaths;
import io.github.test.embed.postgresql.ext.SubdirTempDir;
import org.apache.commons.io.FileUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

/**
 * Uses Flapdoodle's download cache while retaining PostgreSQL's complete bin/lib/share layout.
 * Leases prevent temporary binaries from being removed while another command is using them.
 *
 * @author AI
 */
public final class PostgresArtifactStore {
    private static final Logger logger = LoggerFactory.getLogger (PostgresArtifactStore.class);
    private static final Map<Path, Object> locks = new ConcurrentHashMap<> ();
    private final Path downloadDirectory;
    private final Path binariesDirectory;
    private final DownloadConfig downloadConfig;
    private final ProgressListener progressListener;
    private final boolean cacheBinaries;
    private final Map<String, CachedBinaries> distributions = new HashMap<> ();

    public PostgresArtifactStore (Path downloadDirectory, Path binariesDirectory, DownloadConfig downloadConfig, ProgressListener progressListener, boolean cacheBinaries) {
        this.downloadDirectory = downloadDirectory.toAbsolutePath ().normalize ();
        this.binariesDirectory = binariesDirectory.toAbsolutePath ().normalize ();
        this.downloadConfig = downloadConfig;
        this.progressListener = progressListener;
        this.cacheBinaries = cacheBinaries;
    }

    public Path archiveFor (Distribution distribution) throws IOException {
        Files.createDirectories (downloadDirectory);
        Package pack = new PackagePaths (Command.Postgres).packageFor (distribution);
        URL url = URI.create (pack.url ()).toURL ();
        Path legacyArchive = downloadDirectory.resolve (Path.of (url.getPath ()).getFileName ());
        Path archive;

        synchronized (locks.computeIfAbsent (legacyArchive, (Path ignored) -> new Object ())) {
            if (Files.isRegularFile (legacyArchive) && Files.size (legacyArchive) > 0) {
                archive = legacyArchive;
            }
            else {
                DownloadCache cache = new LocalDownloadCache (downloadDirectory.resolve ("archives"));
                Optional<Path> cached = cache.archiveFor (url, pack.archiveType ());
                if (cached.isPresent ()) {
                    archive = cached.get ();
                }
                else {
                    Path temporary = Files.createTempDirectory (SubdirTempDir.defaultInstance ().asPath (), "download-");
                    Path downloaded = temporary.resolve ("postgresql.archive");
                    try {
                        UrlStreams.asDownloadToPath ()
                                  .download (url, downloaded, downloadConfig.proxyFactory ().map (ProxyFactory::create), downloadConfig.getUserAgent (), downloadConfig.getTimeoutConfig (),
                                             DownloadToPath.downloadCopyListenerDelegatingTo (progressListener));
                        archive = cache.store (url, pack.archiveType (), downloaded);
                    }
                    finally {
                        Files.deleteIfExists (downloaded);
                        Files.deleteIfExists (temporary);
                    }
                }
            }
        }

        return archive;
    }

    public synchronized PreparedBinaries prepare (Distribution distribution, Command command) throws IOException {
        String key = distribution.version ().asInDownloadPath ();
        CachedBinaries cached = distributions.get (key);
        if (cached == null) {
            Path installation = findInstallation (distribution);
            Path base = installation == null || installation.equals (binariesDirectory) ? binariesDirectory : installation.getParent ();
            boolean temporary = false;
            if (installation == null) {
                Files.createDirectories (binariesDirectory);
                base = cacheBinaries ? binariesDirectory.resolve ("pgsql-" + key).normalize () : Files.createTempDirectory (binariesDirectory, "pgsql-" + key + "-");
                temporary = !cacheBinaries;
                if (!base.startsWith (binariesDirectory)) {
                    throw new IOException ("PostgreSQL extraction path escapes the configured directory");
                }
            }
            try {
                synchronized (locks.computeIfAbsent (base, (Path ignored) -> new Object ())) {
                    if (installation == null) {
                        installation = base.resolve ("pgsql");
                    }
                    if (!completeDistribution (installation, distribution)) {
                        Path archive = archiveFor (distribution);
                        PostgresArchiveExtractor.extract (archive, base, new PackagePaths (command).archiveType (distribution));
                    }
                    if (!completeDistribution (installation, distribution)) {
                        throw new IOException ("PostgreSQL archive is missing required binaries or shared data");
                    }
                    Set<Path> files = new LinkedHashSet<> ();
                    for (String subdirectory : List.of ("bin", "lib", "share")) {
                        try (Stream<Path> paths = Files.walk (installation.resolve (subdirectory))) {
                            paths.filter ((Path path) -> Files.isRegularFile (path)).sorted ().forEach (files::add);
                        }
                    }
                    cached = new CachedBinaries (base, installation, files, temporary);
                    distributions.put (key, cached);
                }
            }
            catch (IOException | RuntimeException e) {
                if (temporary) {
                    try {
                        FileUtils.deleteDirectory (base.toFile ());
                    }
                    catch (IOException cleanupFailure) {
                        e.addSuppressed (cleanupFailure);
                    }
                }
                throw e;
            }
        }
        Path executable = cached.installation.resolve ("bin/" + executableName (command, distribution));
        ExtractedFileSet fileSet = ExtractedFileSet.builder (cached.directory)
                                                   .executable (executable)
                                                   .addAllLibraryFiles (cached.files.stream ().filter ((Path path) -> !path.equals (executable)).toList ())
                                                   .build ();
        cached.references++;

        return new PreparedBinaries (fileSet, () -> release (key));
    }

    private synchronized void release (String key) {
        CachedBinaries cached = distributions.get (key);
        if (cached != null) {
            cached.references--;
            if (cached.temporary && cached.references == 0) {
                distributions.remove (key);
                try {
                    if (!cached.directory.startsWith (binariesDirectory) || cached.directory.equals (binariesDirectory)) {
                        throw new IOException ("Refusing to remove a directory outside the temporary binaries directory");
                    }
                    FileUtils.deleteDirectory (cached.directory.toFile ());
                }
                catch (IOException e) {
                    logger.warn ("Cannot remove temporary PostgreSQL binaries at {}", cached.directory, e);
                }
            }
        }
    }

    private Path findInstallation (Distribution distribution) {
        String key = distribution.version ().asInDownloadPath ();
        Path result = null;
        for (Path candidate : List.of (binariesDirectory.resolve ("pgsql-" + key).resolve ("pgsql"), binariesDirectory.resolve ("pgsql"), binariesDirectory)) {
            if (result == null && completeDistribution (candidate, distribution)) {
                result = candidate;
            }
        }

        return result;
    }

    private static boolean completeDistribution (Path base, Distribution distribution) {
        boolean complete = Files.isRegularFile (base.resolve ("share/postgres.bki")) && Files.isDirectory (base.resolve ("lib"));
        for (Command command : Command.values ()) {
            complete = complete && Files.isRegularFile (base.resolve ("bin/" + executableName (command, distribution)));
        }

        return complete;
    }

    private static String executableName (Command command, Distribution distribution) {
        return command.commandName () + (distribution.platform ().operatingSystem () == CommonOS.Windows ? ".exe" : "");
    }

    private static final class CachedBinaries {
        private final Path directory;
        private final Path installation;
        private final Set<Path> files;
        private final boolean temporary;
        private int references;

        private CachedBinaries (Path directory, Path installation, Set<Path> files, boolean temporary) {
            this.directory = directory;
            this.installation = installation;
            this.files = files;
            this.temporary = temporary;
        }
    }

    public static final class PreparedBinaries implements AutoCloseable {
        private final ExtractedFileSet fileSet;
        private final Runnable release;
        private final AtomicBoolean closed = new AtomicBoolean ();

        private PreparedBinaries (ExtractedFileSet fileSet, Runnable release) {
            this.fileSet = fileSet;
            this.release = release;
        }

        public ExtractedFileSet fileSet () {
            return fileSet;
        }

        @Override
        public void close () {
            if (closed.compareAndSet (false, true)) {
                release.run ();
            }
        }
    }
}
