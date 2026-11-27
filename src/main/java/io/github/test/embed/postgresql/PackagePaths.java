package io.github.test.embed.postgresql;

import de.flapdoodle.embed.process.config.store.FileSet;
import de.flapdoodle.embed.process.config.store.FileType;
import de.flapdoodle.embed.process.config.store.Package;
import de.flapdoodle.embed.process.distribution.ArchiveType;
import de.flapdoodle.embed.process.distribution.Distribution;
import de.flapdoodle.os.BitSize;
import de.flapdoodle.os.CommonOS;
import de.flapdoodle.os.OS;

import java.util.Map;

/**
 * Resolves EnterpriseDB archives without coupling download metadata to extraction directories.
 */
public class PackagePaths {
    private static final String DOWNLOAD_BASE = "https://get.enterprisedb.com/postgresql/";
    private static final Map<String, String> WINDOWS_64_REVISIONS = Map.ofEntries (Map.entry ("19.0-1", "19.0-2"), Map.entry ("18.7-1", "18.7-2"), Map.entry ("17.12-1", "17.12-2"),
                                                                                   Map.entry ("16.16-1", "16.16-2"), Map.entry ("15.20-1", "15.20-2"), Map.entry ("14.25-1", "14.25-2"),
                                                                                   Map.entry ("10.1-1", "10.1-2"), Map.entry ("9.6.6-1", "9.6.6-2"));
    private final Command command;

    // @author AI
    public PackagePaths (Command command) {
        this.command = command;
    }

    public Package packageFor (Distribution distribution) {
        String executable = command.commandName () + (distribution.platform ().operatingSystem () == CommonOS.Windows ? ".exe" : "");
        FileSet files = FileSet.builder ().addEntry (FileType.Executable, "pgsql/bin/" + executable).build ();

        return Package.of (archiveType (distribution), files, DOWNLOAD_BASE + archivePath (distribution));
    }

    // @author AI
    public ArchiveType archiveType (Distribution distribution) {
        OS os = distribution.platform ().operatingSystem ();
        ArchiveType type;
        if (os == CommonOS.Linux) {
            type = ArchiveType.TGZ;
        }
        else if (os == CommonOS.Windows || os == CommonOS.OS_X) {
            type = ArchiveType.ZIP;
        }
        else {
            throw new IllegalArgumentException ("Unsupported PostgreSQL platform: " + distribution.platform ());
        }

        return type;
    }

    // @author AI
    public String archivePath (Distribution distribution) {
        OS os = distribution.platform ().operatingSystem ();
        BitSize bits = distribution.platform ().architecture ().bitSize ();
        String version = distribution.version ().asInDownloadPath ();
        String platform;
        if (os == CommonOS.Windows) {
            platform = "windows";
            if (bits == BitSize.B64) {
                version = WINDOWS_64_REVISIONS.getOrDefault (version, version);
            }
            else if (version.equals ("9.5.21-1")) {
                version = "9.5.21-3";
            }
        }
        else if (os == CommonOS.OS_X) {
            platform = "osx";
        }
        else if (os == CommonOS.Linux) {
            platform = "linux";
        }
        else {
            throw new IllegalArgumentException ("Unsupported PostgreSQL platform: " + distribution.platform ());
        }
        String architecture = bits == BitSize.B64 && os != CommonOS.OS_X ? "-x64" : "";
        String suffix = archiveType (distribution) == ArchiveType.TGZ ? ".tar.gz" : ".zip";

        return "postgresql-" + version + "-" + platform + architecture + "-binaries" + suffix;
    }
}
