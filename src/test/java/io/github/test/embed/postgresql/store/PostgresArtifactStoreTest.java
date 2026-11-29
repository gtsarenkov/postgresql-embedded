package io.github.test.embed.postgresql.store;

import de.flapdoodle.embed.process.distribution.ArchiveType;
import de.flapdoodle.embed.process.distribution.Distribution;
import de.flapdoodle.os.CommonOS;
import io.github.test.embed.postgresql.Command;
import io.github.test.embed.postgresql.PackagePaths;
import io.github.test.embed.postgresql.config.RuntimeConfig;
import io.github.test.embed.postgresql.distribution.PostgreSQLVersion;
import io.github.test.embed.postgresql.store.PostgresArtifactStore.PreparedBinaries;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/**
 * @author AI
 */
public class PostgresArtifactStoreTest {
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder ();

    @Test
    public void configuredInstallationIgnoresNestedCache() throws Exception {
        Distribution distribution = distribution();
        Path binaries = temporary.newFolder("binaries").toPath();
        writeInstallation(binaries, distribution);
        writeInstallation(binaries.resolve("pgsql-" + distribution.version().asInDownloadPath()).resolve("pgsql"), distribution);
        Path downloads = temporary.getRoot().toPath().resolve("downloads");
        PostgresArtifactStore store = RuntimeConfig.builder().binariesDirectory(binaries).downloadDirectory(downloads).cacheBinaries(true).build().artifactStore();
        Path executable = binaries.resolve("bin/" + executableName(Command.Postgres, distribution));
        try (PreparedBinaries prepared = store.prepare(distribution, Command.Postgres)) {
            assertEquals(executable, prepared.fileSet().executable());
        }
        assertTrue(Files.exists(executable));
        assertFalse(Files.exists(downloads));
    }

    @Test
    public void existingInstallationIsUsedWithoutDownloadsAndSurvivesCleanup () throws Exception {
        Distribution distribution = distribution ();
        Path installation = temporary.newFolder ("installation").toPath ();
        writeInstallation (installation, distribution);
        Path downloads = temporary.getRoot ().toPath ().resolve ("downloads");
        PostgresArtifactStore store = RuntimeConfig.builder ()
                                                   .binariesDirectory (installation)
                                                   .downloadDirectory (downloads)
                                                   .cacheBinaries (false)
                                                   .build ()
                                                   .artifactStore ();
        Path postgres = installation.resolve ("bin/" + executableName (Command.Postgres, distribution));
        try (PreparedBinaries server = store.prepare (distribution, Command.Postgres); PreparedBinaries helper = store.prepare (distribution, Command.InitDb)) {
            assertEquals (postgres, server.fileSet ().executable ());
            assertEquals (installation, server.fileSet ().baseDir ());
            assertEquals (installation.resolve ("bin/" + executableName (Command.InitDb, distribution)), helper.fileSet ().executable ());
        }
        assertTrue (Files.exists (postgres));
        assertTrue (Files.exists (installation.resolve ("share/postgres.bki")));
        assertFalse (Files.exists (downloads));
    }

    @Test
    public void configuredDirectoryRetainsNewBinariesWithCachingEnabled() throws Exception {
        Distribution distribution = distribution();
        Path binaries = temporary.getRoot().toPath().resolve("missing-binaries");
        Path downloads = temporary.newFolder("downloads").toPath();
        writeArchive(downloads, distribution, true);
        PostgresArtifactStore store = RuntimeConfig.builder().binariesDirectory(binaries).downloadDirectory(downloads).cacheBinaries(true).build().artifactStore();
        Path executable = binaries.resolve("bin/" + executableName(Command.Postgres, distribution));
        try (PreparedBinaries prepared = store.prepare(distribution, Command.Postgres)) {
            assertEquals(binaries, prepared.fileSet().baseDir());
            assertEquals(executable, prepared.fileSet().executable());
            assertTrue(Files.exists(executable));
        }
        assertTrue(Files.exists(executable));
    }

    @Test
    public void configuredDirectoryDropsOnlyNewBinariesWhenCachingIsDisabled() throws Exception {
        Distribution distribution = distribution();
        Path binaries = temporary.newFolder("binaries").toPath();
        Path downloads = temporary.newFolder("downloads").toPath();
        writeArchive(downloads, distribution, true);
        PostgresArtifactStore store = RuntimeConfig.builder().binariesDirectory(binaries).downloadDirectory(downloads).cacheBinaries(false).build().artifactStore();
        Path marker = binaries.resolve("caller.txt");
        Path executable = binaries.resolve("bin/" + executableName(Command.Postgres, distribution));
        try (PreparedBinaries prepared = store.prepare(distribution, Command.Postgres)) {
            assertEquals(executable, prepared.fileSet().executable());
            assertTrue(Files.isRegularFile(executable));
            Files.writeString(marker, "caller data");
        }
        assertFalse(Files.exists(executable));
        assertEquals("caller data", Files.readString(marker));
    }

    @Test
    public void incompleteInstallationDoesNotFallBackToNestedCache() throws Exception {
        Distribution distribution = distribution();
        Path installation = temporary.newFolder("installation").toPath();
        writeInstallation(installation, distribution);
        Path postgres = installation.resolve("bin/" + executableName(Command.Postgres, distribution));
        Files.writeString(postgres, "existing executable");
        Files.delete(installation.resolve("bin/" + executableName(Command.InitDb, distribution)));
        Path nestedInstallation = installation.resolve("pgsql-" + distribution.version().asInDownloadPath()).resolve("pgsql");
        writeInstallation(nestedInstallation, distribution);
        Path downloads = temporary.getRoot().toPath().resolve("downloads");
        PostgresArtifactStore store = RuntimeConfig.builder().binariesDirectory(installation).downloadDirectory(downloads).cacheBinaries(false).build().artifactStore();
        assertThrows(IOException.class, () -> store.prepare(distribution, Command.Postgres));
        assertEquals("existing executable", Files.readString(postgres));
        assertFalse(Files.exists(installation.resolve("bin/" + executableName(Command.InitDb, distribution))));
        assertTrue(Files.exists(nestedInstallation.resolve("share/postgres.bki")));
        assertFalse(Files.exists(downloads));
    }

    private void writeInstallation (Path installation, Distribution distribution) throws IOException {
        Files.createDirectories (installation.resolve ("bin"));
        Files.createDirectories (installation.resolve ("lib"));
        Files.createDirectories (installation.resolve ("share"));
        Files.writeString (installation.resolve ("share/postgres.bki"), "shared data");
        for (Command command : Command.values ()) {
            Files.writeString (installation.resolve ("bin/" + executableName (command, distribution)), "executable");
        }
    }

    private String executableName (Command command, Distribution distribution) {
        return command.commandName () + (distribution.platform ().operatingSystem () == CommonOS.Windows ? ".exe" : "");
    }

    @Test
    public void defaultTemporaryBinariesAreRemovedAfterTheLastCommand() throws Exception {
        Distribution distribution = distribution();
        Path downloads = temporary.newFolder("downloads").toPath();
        writeArchive(downloads, distribution, true);
        PostgresArtifactStore store = RuntimeConfig.builder().downloadDirectory(downloads).build().artifactStore();
        Path binaries;
        try (PreparedBinaries server = store.prepare(distribution, Command.Postgres); PreparedBinaries helper = store.prepare(distribution, Command.InitDb)) {
            binaries = server.fileSet().baseDir();
            assertEquals(binaries, helper.fileSet().baseDir());
            server.close();
            assertTrue(Files.exists(helper.fileSet().executable()));
            assertTrue(Files.exists(binaries.resolve("share/postgres.bki")));
        }
        assertFalse(Files.exists(binaries));
    }

    @Test
    public void cachedDistributionCanBeReusedWithoutAnArchive () throws Exception {
        Distribution distribution = distribution ();
        Path downloads = temporary.newFolder ("downloads").toPath ();
        Path binaries = temporary.newFolder ("binaries").toPath ();
        Path archive = writeArchive (downloads, distribution, true);
        PostgresArtifactStore first = RuntimeConfig.builder ().downloadDirectory (downloads).binariesDirectory (binaries).cacheBinaries (true).build ().artifactStore ();
        Path executable;
        try (PreparedBinaries prepared = first.prepare (distribution, Command.Postgres)) {
            executable = prepared.fileSet ().executable ();
        }
        Files.delete (archive);
        Path unusedDownloads = temporary.getRoot ().toPath ().resolve ("unused-downloads");
        PostgresArtifactStore second = RuntimeConfig.builder ().downloadDirectory (unusedDownloads).binariesDirectory (binaries).build ().artifactStore ();
        try (PreparedBinaries prepared = second.prepare (distribution, Command.Postgres)) {
            assertEquals (executable, prepared.fileSet ().executable ());
            assertTrue (Files.exists (executable));
        }
        assertTrue (Files.exists (executable));
        assertFalse (Files.exists (unusedDownloads));
    }

    @Test
    public void failedExtractionLeavesConfiguredDirectoryEmpty() throws Exception {
        Distribution distribution = distribution ();
        Path downloads = temporary.newFolder ("downloads").toPath ();
        Path binaries = temporary.newFolder ("binaries").toPath ();
        writeArchive (downloads, distribution, false);
        PostgresArtifactStore store = RuntimeConfig.builder ().downloadDirectory (downloads).binariesDirectory (binaries).cacheBinaries (false).build ().artifactStore ();
        assertThrows (IOException.class, () -> store.prepare (distribution, Command.Postgres));
        try (java.util.stream.Stream<Path> contents = Files.list (binaries)) {
            assertEquals (0, contents.count ());
        }
    }

    @Test
    public void zipEntriesCannotEscapeTheExtractionDirectory () throws Exception {
        Path archive = temporary.newFile ("malicious.zip").toPath ();
        try (ZipOutputStream zip = new ZipOutputStream (Files.newOutputStream (archive))) {
            addFile (zip, "../escaped");
        }
        Path destination = temporary.newFolder ("extracted").toPath ();
        assertThrows (IOException.class, () -> PostgresArchiveExtractor.extract (archive, destination, ArchiveType.ZIP));
        assertFalse (Files.exists (destination.getParent ().resolve ("escaped")));
    }

    private Distribution distribution () {
        Distribution distribution = Distribution.detectFor (CommonOS.list (), PostgreSQLVersion.Main.PRODUCTION);
        assumeTrue (new PackagePaths (Command.Postgres).archiveType (distribution) == ArchiveType.ZIP);

        return distribution;
    }

    private Path writeArchive (Path downloads, Distribution distribution, boolean complete) throws IOException {
        String url = new PackagePaths (Command.Postgres).packageFor (distribution).url ();
        Path archive = downloads.resolve (Path.of (URI.create (url).getPath ()).getFileName ());
        try (ZipOutputStream zip = new ZipOutputStream (Files.newOutputStream (archive))) {
            for (Command command : Command.values ()) {
                String suffix = distribution.platform ().operatingSystem () == CommonOS.Windows ? ".exe" : "";
                addFile (zip, "pgsql/bin/" + command.commandName () + suffix);
            }
            addFile (zip, "pgsql/lib/library");
            if (complete) {
                addFile (zip, "pgsql/share/postgres.bki");
            }
        }

        return archive;
    }

    private static void addFile (ZipOutputStream zip, String name) throws IOException {
        zip.putNextEntry (new ZipEntry (name));
        zip.write (1);
        zip.closeEntry ();
    }
}
