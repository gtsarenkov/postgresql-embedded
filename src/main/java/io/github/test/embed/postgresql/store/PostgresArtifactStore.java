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
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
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
    private static final Map<Path, CachedBinaries> activeInstallations = new ConcurrentHashMap<>();
    private final Path downloadDirectory;
    private final Path binariesDirectory;
    private final DownloadConfig downloadConfig;
    private final ProgressListener progressListener;
    private final boolean cacheBinaries;
    private final Map<String, Path> temporaryInstallations = new HashMap<>();

    public PostgresArtifactStore(Path downloadDirectory, Path binariesDirectory, DownloadConfig downloadConfig, ProgressListener progressListener, boolean cacheBinaries) {
        this.downloadDirectory = downloadDirectory == null ? null : downloadDirectory.toAbsolutePath().normalize();
        this.binariesDirectory = binariesDirectory == null ? null : binariesDirectory.toAbsolutePath().normalize();
        this.downloadConfig = downloadConfig;
        this.progressListener = progressListener;
        this.cacheBinaries = cacheBinaries;
    }

    public Path archiveFor(Distribution distribution) throws IOException {
        Path archiveDirectory = downloadDirectory == null ? SubdirTempDir.defaultInstance().asPath().resolve("downloads") : downloadDirectory;
        Files.createDirectories(archiveDirectory);
        Package pack = new PackagePaths(Command.Postgres).packageFor(distribution);
        URL url = URI.create(pack.url()).toURL();
        Path legacyArchive = archiveDirectory.resolve(Path.of(url.getPath()).getFileName());
        Path archive;

        synchronized (locks.computeIfAbsent(legacyArchive, (Path ignored) -> new Object())) {
            if (Files.isRegularFile(legacyArchive) && Files.size(legacyArchive) > 0) {
                archive = legacyArchive;
            } else {
                DownloadCache cache = new LocalDownloadCache(archiveDirectory.resolve("archives"));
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

    public synchronized PreparedBinaries prepare(Distribution distribution, Command command) throws IOException {
        Path installation = installationDirectory(distribution.version().asInDownloadPath());
        ExtractedFileSet fileSet;
        synchronized (locks.computeIfAbsent(installation, (Path ignored) -> new Object())) {
            CachedBinaries cached = activeInstallations.get(installation);
            if (cached == null) {
                cached = prepareInstallation(installation, distribution, command);
                activeInstallations.put(installation, cached);
            }
            Path executable = installation.resolve("bin/" + executableName(command, distribution));
            fileSet = ExtractedFileSet.builder(installation)
                                      .executable(executable)
                                      .addAllLibraryFiles(cached.files.stream().filter((Path path) -> !path.equals(executable)).toList())
                                      .build();
            cached.references++;
        }

        return new PreparedBinaries(fileSet, () -> release(installation));
    }

    private Path installationDirectory(String key) throws IOException {
        Path installation = binariesDirectory;
        if (installation == null) {
            Path root = Files.createDirectories(SubdirTempDir.defaultInstance().asPath().toAbsolutePath().normalize().resolve("binaries"));
            if (cacheBinaries) {
                installation = root.resolve("pgsql-" + key).normalize();
                if (!root.equals(installation.getParent())) {
                    throw new IOException("Invalid PostgreSQL extraction directory for version " + key);
                }
            } else {
                installation = temporaryInstallations.get(key);
                if (installation == null || !Files.isDirectory(installation)) {
                    installation = Files.createTempDirectory(root, "pgsql-" + key + "-");
                    temporaryInstallations.put(key, installation);
                }
            }
        }

        return installation;
    }

    private CachedBinaries prepareInstallation(Path installation, Distribution distribution, Command command) throws IOException {
        List<Path> installedEntries = new ArrayList<>();
        boolean ownsDirectory = binariesDirectory == null && !cacheBinaries;
        try {
            if (!completeDistribution(installation, distribution)) {
                if (Files.exists(installation, LinkOption.NOFOLLOW_LINKS)) {
                    try (Stream<Path> entries = Files.list(installation)) {
                        if (entries.findAny().isPresent()) {
                            throw new IOException("PostgreSQL installation is incomplete at " + installation + ". Use an empty directory or a complete installation.");
                        }
                    }
                } else {
                    Files.createDirectories(installation.getParent());
                    Files.createDirectory(installation);
                    ownsDirectory = true;
                }
                unpack(installation, distribution, command, installedEntries);
            }

            Set<Path> files = new LinkedHashSet<>();
            for (String subdirectory : List.of("bin", "lib", "share")) {
                try (Stream<Path> paths = Files.walk(installation.resolve(subdirectory))) {
                    paths.filter((Path path) -> Files.isRegularFile(path)).sorted().forEach(files::add);
                }
            }
            return new CachedBinaries(files, cacheBinaries ? List.of() : installedEntries, !cacheBinaries && ownsDirectory);
        } catch (IOException | RuntimeException e) {
            try {
                removeInstalledEntries(installation, installedEntries, ownsDirectory);
            } catch (IOException cleanupFailure) {
                e.addSuppressed(cleanupFailure);
            }
            throw e;
        }
    }

    private void unpack(Path installation, Distribution distribution, Command command, List<Path> installedEntries) throws IOException {
        Path archive = archiveFor(distribution);
        Path staging = Files.createTempDirectory(installation, ".extracting-");
        try {
            PostgresArchiveExtractor.extract(archive, staging, new PackagePaths(command).archiveType(distribution));
            Path extracted = staging.resolve("pgsql");
            if (!completeDistribution(extracted, distribution)) {
                throw new IOException("PostgreSQL archive is missing required binaries or shared data");
            }
            // Validate the archive before moving its installation into the caller's directory.
            try (Stream<Path> entries = Files.list(extracted)) {
                for (Path entry : entries.toList()) {
                    Path target = installation.resolve(entry.getFileName());
                    Files.move(entry, target);
                    installedEntries.add(target);
                }
            }
        } finally {
            FileUtils.deleteDirectory(staging.toFile());
        }
    }

    private static void release(Path installation) {
        synchronized (locks.get(installation)) {
            CachedBinaries cached = activeInstallations.get(installation);
            if (--cached.references == 0) {
                activeInstallations.remove(installation);
                try {
                    removeInstalledEntries(installation, cached.temporaryEntries, cached.removeDirectory);
                } catch (IOException e) {
                    logger.warn("Cannot remove temporary PostgreSQL binaries at {}", installation, e);
                }
            }
        }
    }

    private static void removeInstalledEntries(Path installation, List<Path> installedEntries, boolean removeDirectory) throws IOException {
        for (Path entry : installedEntries) {
            if (Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) {
                FileUtils.deleteDirectory(entry.toFile());
            } else {
                Files.deleteIfExists(entry);
            }
        }
        if (removeDirectory) {
            try {
                Files.deleteIfExists(installation);
            } catch (DirectoryNotEmptyException ignored) {
                // Leave any files added by the caller in place.
            }
        }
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
        private final Set<Path> files;
        private final List<Path> temporaryEntries;
        private final boolean removeDirectory;
        private int references;

        private CachedBinaries(Set<Path> files, List<Path> temporaryEntries, boolean removeDirectory) {
            this.files = files;
            this.temporaryEntries = temporaryEntries;
            this.removeDirectory = removeDirectory;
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
