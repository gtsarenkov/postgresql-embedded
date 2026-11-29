package io.github.test.embed.postgresql;

import io.github.test.embed.postgresql.config.RuntimeConfig;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Path;

public class TestPostgresCachedDirStarter extends TestPostgresStarter {
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    @Override
    protected RuntimeConfig buildRuntimeConfig() {
        Path directory = temporary.getRoot().toPath();
        return RuntimeConfig.builder().binariesDirectory(directory).cacheBinaries(true).build();
    }
}
