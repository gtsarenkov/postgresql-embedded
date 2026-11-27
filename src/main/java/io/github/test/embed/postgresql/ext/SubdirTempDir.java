package io.github.test.embed.postgresql.ext;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * @author Ilya Sadykov
 * Temporary directory within the configured system temporary directory.
 */
public class SubdirTempDir {
    private static final Path tempDir;
    private static final SubdirTempDir instance = new SubdirTempDir();

    static {
        try {
            String customTempDir = System.getProperty("de.flapdoodle.embed.io.tmpdir");
            if (customTempDir != null) {
                tempDir = Files.createDirectories(Path.of(customTempDir));
            } else {
                tempDir = Files.createTempDirectory(Path.of(System.getProperty("java.io.tmpdir")), "postgresql-embed-");
            }
            tempDir.toFile().deleteOnExit();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to create PostgreSQL temporary directory", e);
        }
    }

    public static SubdirTempDir defaultInstance() {
        return instance;
    }

    public File asFile() {
        return tempDir.toFile();
    }

    // @author AI
    public Path asPath() {
        return tempDir;
    }
}
