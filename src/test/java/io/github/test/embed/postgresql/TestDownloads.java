package io.github.test.embed.postgresql;

import de.flapdoodle.embed.process.distribution.Distribution;
import de.flapdoodle.os.CommonArchitecture;
import de.flapdoodle.os.CommonOS;
import de.flapdoodle.os.ImmutablePlatform;
import io.github.test.embed.postgresql.distribution.PostgreSQLVersion;
import org.junit.Test;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;

import static org.junit.Assert.assertEquals;

public class TestDownloads {

    @Test
    public void testDownloads() throws IOException, NoSuchFieldException {
        for (PostgreSQLVersion.Main version : PostgreSQLVersion.Main.values()) {
            if (!PostgreSQLVersion.Main.class.getField(version.name()).isAnnotationPresent(Deprecated.class)) {
                for (CommonOS os : new CommonOS[] {CommonOS.OS_X, CommonOS.Windows}) {
                    Distribution distribution = Distribution.of(version, ImmutablePlatform.builder().operatingSystem(os)
                        .architecture(CommonArchitecture.X86_64).build());
                    String url = new PackagePaths(Command.Postgres).packageFor(distribution).url();
                    HttpURLConnection connection = (HttpURLConnection) URI.create(url).toURL().openConnection();
                    try {
                        connection.setConnectTimeout(30000);
                        connection.setReadTimeout(30000);
                        connection.setRequestMethod("HEAD");
                        assertEquals("Distribution download: " + distribution, 200, connection.getResponseCode());
                    } finally {
                        connection.disconnect();
                    }
                }
            }
        }
    }
}
