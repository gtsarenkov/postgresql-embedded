package io.github.test.embed.postgresql.config;

import io.github.test.embed.postgresql.EmbeddedPostgres;
import org.junit.Assert;
import org.junit.Test;

import static org.hamcrest.core.IsNot.not;
import static org.junit.Assert.assertThat;

public class StorageTest {

	@Test
	public void itShouldAllowToMakeTwoStorageWithOneDatabaseName() throws Exception {
		final AbstractPostgresConfig.Storage storage0 = new AbstractPostgresConfig.Storage(EmbeddedPostgres.DEFAULT_DB_NAME);
		Assert.assertTrue(storage0.dbDir().exists());

		final AbstractPostgresConfig.Storage storage1 = new AbstractPostgresConfig.Storage(EmbeddedPostgres.DEFAULT_DB_NAME);
		Assert.assertTrue(storage1.dbDir().exists());

		assertThat(storage0.dbDir().getPath(), not(storage1.dbDir().getPath()));
	}
}
