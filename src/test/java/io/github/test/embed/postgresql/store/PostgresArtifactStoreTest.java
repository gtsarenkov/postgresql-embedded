package io.github.test.embed.postgresql.store;

import de.flapdoodle.embed.process.distribution.ArchiveType;
import de.flapdoodle.embed.process.distribution.Distribution;
import de.flapdoodle.os.CommonOS;
import io.github.test.embed.postgresql.Command;
import io.github.test.embed.postgresql.config.RuntimeConfig;
import io.github.test.embed.postgresql.distribution.PostgreSQLVersion;
import io.github.test.embed.postgresql.PackagePaths;
import io.github.test.embed.postgresql.store.PostgresArtifactStore.PreparedBinaries;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import org.junit.Test;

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
    public void temporaryBinariesSurviveUntilTheLastCommandCloses () throws Exception {
        Distribution distribution = distribution ();
        Path downloads = temporary.newFolder ("downloads").toPath ();
        Path binaries = temporary.newFolder ("binaries").toPath ();
        writeArchive (downloads, distribution, true);
        PostgresArtifactStore store = RuntimeConfig.builder ().downloadDirectory (downloads).binariesDirectory (binaries).cacheBinaries (false).build ().artifactStore ();
        PreparedBinaries server = store.prepare (distribution, Command.Postgres);
        PreparedBinaries helper = store.prepare (distribution, Command.InitDb);
        Path directory = helper.fileSet ().baseDir ();
        server.close ();
        assertTrue (Files.exists (helper.fileSet ().executable ()));
        assertTrue (Files.exists (directory.resolve ("pgsql/share/postgres.bki")));
        helper.close ();
        helper.close ();
        assertFalse (Files.exists (directory));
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
        PostgresArtifactStore second = RuntimeConfig.builder ().downloadDirectory (downloads).binariesDirectory (binaries).cacheBinaries (true).build ().artifactStore ();
        try (PreparedBinaries prepared = second.prepare (distribution, Command.Postgres)) {
            assertEquals (executable, prepared.fileSet ().executable ());
            assertTrue (Files.exists (executable));
        }
    }

    @Test
    public void failedExtractionRemovesTemporaryBinaries () throws Exception {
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
