package io.github.test.embed.postgresql;

import io.github.test.embed.postgresql.config.RuntimeConfig;

import java.nio.file.Path;

public class TestPostgresCachedDirStarter extends TestPostgresStarter {

    @Override
    protected RuntimeConfig buildRuntimeConfig() {
        Path directory = Path.of(System.getProperty("java.io.tmpdir"), "pgembed");
        return RuntimeConfig.builder().binariesDirectory(directory).cacheBinaries(true).build();
    }
}
