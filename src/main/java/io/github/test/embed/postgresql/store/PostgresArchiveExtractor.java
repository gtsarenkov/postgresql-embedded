package io.github.test.embed.postgresql.store;

import de.flapdoodle.embed.process.distribution.ArchiveType;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;

import java.io.BufferedInputStream;
import java.io.InputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.GZIPInputStream;

/**
 * Extracts PostgreSQL's directory tree, including libraries, shared data and Unix links.
 * Archive entries and link targets must remain within the extraction directory.
 *
 * @author AI
 */
final class PostgresArchiveExtractor {
    private PostgresArchiveExtractor () {
    }

    static void extract (Path archive, Path directory, ArchiveType type) throws IOException {
        Path root = directory.toAbsolutePath ().normalize ();
        Files.createDirectories (root);
        List<ArchiveLink> links = new ArrayList<> ();
        if (type == ArchiveType.ZIP) {
            extractZip (archive, root, links);
        }
        else if (type == ArchiveType.TGZ) {
            extractTar (archive, root, links);
        }
        else {
            throw new IOException ("Unsupported PostgreSQL archive type: " + type);
        }
        for (ArchiveLink link : links) {
            ensureParent (root, link.destination ());
            Files.deleteIfExists (link.destination ());
            if (link.symbolic ()) {
                Files.createSymbolicLink (link.destination (), link.destination ().getParent ().relativize (link.target ()));
            }
            else {
                Files.createLink (link.destination (), link.target ());
            }
        }
    }

    private static void extractZip (Path archive, Path root, List<ArchiveLink> links) throws IOException {
        try (ZipFile zip = ZipFile.builder ().setPath (archive).get ()) {
            Enumeration<ZipArchiveEntry> entries = zip.getEntries ();
            while (entries.hasMoreElements ()) {
                ZipArchiveEntry entry = entries.nextElement ();
                String name = entry.getName ().replace ('\\', '/');
                if (!skip (name)) {
                    Path destination = destination (root, name);
                    if (entry.isUnixSymlink ()) {
                        links.add (link (root, destination, zip.getUnixSymlink (entry), true));
                    }
                    else if (entry.isDirectory ()) {
                        ensureParent (root, destination);
                        Files.createDirectories (destination);
                    }
                    else {
                        try (InputStream input = zip.getInputStream (entry)) {
                            writeFile (root, destination, input, name);
                        }
                    }
                }
            }
        }
    }

    private static void extractTar (Path archive, Path root, List<ArchiveLink> links) throws IOException {
        try (InputStream input = new BufferedInputStream (Files.newInputStream (archive)); GZIPInputStream gzip = new GZIPInputStream (input); TarArchiveInputStream tar = new TarArchiveInputStream (
            gzip)) {
            TarArchiveEntry entry;
            while ((entry = tar.getNextEntry ()) != null) {
                String name = entry.getName ().replace ('\\', '/');
                if (!skip (name)) {
                    Path destination = destination (root, name);
                    if (entry.isSymbolicLink () || entry.isLink ()) {
                        links.add (link (root, destination, entry.getLinkName (), entry.isSymbolicLink ()));
                    }
                    else if (entry.isDirectory ()) {
                        ensureParent (root, destination);
                        Files.createDirectories (destination);
                    }
                    else if (entry.isFile ()) {
                        writeFile (root, destination, tar, name);
                    }
                }
            }
        }
    }

    private static boolean skip (String name) {
        return name.matches ("(?i)^(?:\\./)?pgsql/(?:doc|include|symbols|pgAdmin[^/]*|StackBuilder)(?:/.*)?$");
    }

    private static Path destination (Path root, String name) throws IOException {
        Path destination = root.resolve (name).normalize ();
        if (!destination.startsWith (root)) {
            throw new IOException ("PostgreSQL archive entry escapes the extraction directory");
        }

        return destination;
    }

    private static ArchiveLink link (Path root, Path destination, String name, boolean symbolic) throws IOException {
        Path target = (symbolic ? destination.getParent () : root).resolve (name).normalize ();
        if (!target.startsWith (root)) {
            throw new IOException ("PostgreSQL archive link escapes the extraction directory");
        }

        return new ArchiveLink (destination, target, symbolic);
    }

    private static void ensureParent (Path root, Path destination) throws IOException {
        Path parent = destination.equals (root) ? root : destination.getParent ();
        Path existing = parent;
        while (!Files.exists (existing, LinkOption.NOFOLLOW_LINKS)) {
            existing = existing.getParent ();
        }
        if (!existing.toRealPath ().startsWith (root.toRealPath ())) {
            throw new IOException ("PostgreSQL extraction parent points outside the extraction directory");
        }
        Files.createDirectories (parent);
    }

    private static void writeFile (Path root, Path destination, InputStream input, String name) throws IOException {
        ensureParent (root, destination);
        Files.copy (input, destination, StandardCopyOption.REPLACE_EXISTING);
        if (name.matches ("^(?:\\./)?pgsql/bin/.+")) {
            if (!Files.isExecutable (destination) && !destination.toFile ().setExecutable (true, false)) {
                throw new IOException ("Cannot set executable permission on PostgreSQL binary: " + destination);
            }
        }
    }

    private record ArchiveLink(Path destination, Path target, boolean symbolic) {
    }
}
