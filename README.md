# Embedded PostgreSQL Server
[![Upstream Maven Central](https://maven-badges.herokuapp.com/maven-central/ru.yandex.qatools.embed/postgresql-embedded/badge.svg?style=flat)](https://maven-badges.herokuapp.com/maven-central/ru.yandex.qatools.embed/postgresql-embedded)
[![Build status](https://travis-ci.org/yandex-qatools/postgresql-embedded.svg?branch=master)](https://travis-ci.org/yandex-qatools/postgresql-embedded/)
[![Windows build status](https://ci.appveyor.com/api/projects/status/00ov87k6fe2euwvo?svg=true)](https://ci.appveyor.com/project/smecsia/postgresql-embedded)

Embedded PostgreSQL server provides a platform neutral way for running postgres binaries in unittests.
This library is based on [Flapdoodle OSS's embed process](https://github.com/flapdoodle-oss/de.flapdoodle.embed.process).

## Motivation of the fork
This fork has been created to adopt project under Windows environment and keep it more or less use of latest [Flapdoodle OSS's embed process](https://github.com/flapdoodle-oss/de.flapdoodle.embed.process). This version uses `de.flapdoodle.embed:de.flapdoodle.embed.process:5.0.0` and requires Java 21.

The refactorings of the library was not backwards compatible, thus breaking changes introduced in this project as well.

## Gradle build
Use gradle to make Jar out of this repository. Maven's pom.xml is not updated (at least now).
The artifact version is `5.0.0`. Build it locally before using it; this change does not publish a binary distribution.

This fork uses the Java package `io.github.test.embed.postgresql` and the artifact coordinates
`io.github.test.embed:postgresql-embedded`. Build the artifact locally before using the dependency examples below.

This version extends original library to fix some issues when running under Windows environments.
It uses pg_ctl to start postgres (in order to be able to start from SYSTEM account, i.e. default when Jenkins is running as a service).

### Special handling of quotes under Windows
There is JDK-8221858 (not public) which changes command line behaviour under Windows if Security manager is available.
To make story short you need to add -Djdk.lang.Process.allowAmbiguousCommands=false if you need to use double quotes in additional parameters.

Original [Release Notes](https://www.oracle.com/technetwork/java/javase/11-0-5-oracle-relnotes-5592801.html) for JDK 11.0.5.

## Note: this project is not being actively maintained anymore
Sorry for any inconvinience, but this project needs active maintainers. If anyone is interested in becoming the maintainer - please let me ([@smecsia](https://github.com/smecsia)) know.

## Officially recommended alternative
Please be advised that the main maintainer of this project has successfully migrated to the use of [Test Containers project](https://www.testcontainers.org/modules/databases/postgres/). This is the best possible alternative nowadays.

## Motivation

* It's much easier than installing specific version manually
* You can choose the version right from the code
* You can start your development environment with the PostgreSQL embedded with the single command

### Maven

Add the following dependency to your pom.xml:
```xml
<dependency>
    <groupId>io.github.test.embed</groupId>
    <artifactId>postgresql-embedded</artifactId>
    <version>5.0.0</version>
</dependency>
```
### Gradle

Add a line to build.gradle:
```groovy
testImplementation 'io.github.test.embed:postgresql-embedded:5.0.0'
```

## Flapdoodle 5 migration

Runtime settings now use `io.github.test.embed.postgresql.config.RuntimeConfig`.
Keep automatically acquired binaries with `RuntimeConfig.builder().cacheBinaries(true).build()`.
Use `downloadConfig` and `progressListener` on that builder to customize downloads.
Start a configured server with `PostgresProcess.start(config, runtime)`.
The generic starter/executable hierarchy and the implementations inside Flapdoodle packages have been removed.
By default, temporary binaries stay available until the server and its helper commands have all stopped, then are removed.
Enable `cacheBinaries(true)` to cache automatically extracted installations.

### Use an existing PostgreSQL installation

To skip downloading and extracting a distribution, point the runtime at the installation root containing `bin`, `lib` and `share`:

```java
RuntimeConfig runtime = RuntimeConfig.builder()
    .binariesDirectory(Path.of("/path/to/pgsql"))
    .build();
```

`binariesDirectory` names the installation root. A complete installation is reused directly. For a missing or empty directory, the archive is unpacked so that `bin`, `lib` and `share` are directly inside the configured root. An incomplete, nonempty directory causes an error.
Set `cacheBinaries(true)` to keep newly unpacked binaries after shutdown, including when unpacking into a configured `binariesDirectory`. By default, the library removes binaries it unpacked after the last command stops. It always preserves pre-existing installations.
`EmbeddedPostgres.cachedRuntimeConfig(path)` provides the equivalent configuration for the convenience facade.
Use `downloadDirectory` to set the archive cache location. The default is the `downloads` directory in the temporary workspace.
Set the PostgreSQL data directory with `new AbstractPostgresConfig.Storage(databaseName, dataDirectory)`. The library keeps a supplied data path. Omitting the path creates a temporary directory and enables cleanup after shutdown. Use `new AbstractPostgresConfig.Storage(databaseName, dataDirectory, temporary)` to override the existing `isTmpDir()` flag for either kind of directory.
Within a JVM, starts are coordinated by the normalized absolute data path. A competing start fails while that path is in use, including during initialization and cleanup. Coordinate reuse between separate JVMs outside the library.

Inventory fixtures use `<ROOT_PROJECT>/../ExternalTools/src/postgres/pgsql` by default. Override the path with the JVM system property `PG_ROOT`.
Gradle forwards `-DPG_ROOT=...` to test JVMs; relative overrides are resolved against the Gradle root project.

## Howto

Here is the example of how to launch and use the embedded PostgreSQL instance
```java
import io.github.test.embed.postgresql.EmbeddedPostgres;

import static io.github.test.embed.postgresql.distribution.PostgreSQLVersion.Main.PRODUCTION;

// starting Postgres
final EmbeddedPostgres postgres = new EmbeddedPostgres(PRODUCTION);
// predefined data directory
// final EmbeddedPostgres postgres = new EmbeddedPostgres(PRODUCTION, "/path/to/predefined/data/directory");
final String url = postgres.start("localhost", 5432, "dbName", "userName", "password");

// connecting to a running Postgres and feeding up the database
final Connection conn = DriverManager.getConnection(url);
conn.createStatement().execute("CREATE TABLE films (code char(5));");
conn.createStatement().execute("INSERT INTO films VALUES ('movie');");

// ... or you can execute SQL files...
//postgres.getProcess().importFromFile(new File("someFile.sql"))
// ... or even SQL files with PSQL variables in them...
//postgres.getProcess().importFromFileWithArgs(new File("someFile.sql"), "-v", "tblName=someTable")
// ... or even restore database from dump file
//postgres.getProcess().restoreFromFile(new File("src/test/resources/test.binary_dump"))

// performing some assertions
final Statement statement = conn.createStatement();
assertThat(statement.execute("SELECT * FROM films;"), is(true));
assertThat(statement.getResultSet().next(), is(true));
assertThat(statement.getResultSet().getString("code"), is("movie"));

// close db connection
conn.close();
// stop Postgres
postgres.stop();
```

Note that EmbeddedPostgres implements [java.lang.AutoCloseable](https://docs.oracle.com/javase/7/docs/api/java/lang/AutoCloseable.html),
which means that you can use it with a [try-with-resources](https://docs.oracle.com/javase/tutorial/essential/exceptions/tryResourceClose.html)
statement (in Java >= 7) to have it automatically stopped.

### How to avoid archive extraction on every run

You can specify the cached artifact store to avoid archives downloading and extraction (in case if a directory remains on every run).
```java
final EmbeddedPostgres postgres = new EmbeddedPostgres();
postgres.start(cachedRuntimeConfig(Path.of("/path/to/my/extracted/postgres")));
```

### How to configure logging

Just configure your own `slf4j` appenders. Here is the example of typical `src/test/resources/log4j.properties` file:

```java
# suppress inspection "UnusedProperty" for whole file
log4j.rootLogger=DEBUG, stdout

# reduce logging for postgresql-embedded
log4j.logger.io.github.test.embed=INFO
log4j.logger.de.flapdoodle.embed=INFO

# Direct log messages to stdout
log4j.appender.stdout=org.apache.log4j.ConsoleAppender
log4j.appender.stdout.Target=System.out
log4j.appender.stdout.layout=org.apache.log4j.PatternLayout
log4j.appender.stdout.layout.ConversionPattern=%d{yyyy-MM-dd HH:mm:ss} %-5p %c{1}:%L - %m%n
log4j.throwableRenderer=org.apache.log4j.EnhancedThrowableRenderer
```

### How to use your custom version of PostgreSQL

Pass the required `de.flapdoodle.embed.process.distribution.Version` interface implementation as a first argument of the `EmbeddedPostgres` object:

```java
final EmbeddedPostgres postgres = new EmbeddedPostgres(() -> (IS_OS_WINDOWS) ? "9.6.2-2" : "9.6.2-1");
```

### Known issues
* A lot of issues have been reported for this library under Windows. Please try to use the suggested way of start up and use
the cached artifact storage (to avoid extraction of the archive as extraction is extremely slow under Windows):
```java
postgres.start(cachedRuntimeConfig(Path.of("C:\\Users\\vasya\\pgembedded-installation")));
```

* PostgreSQL server is known to not start under the privileged user (which means you cannot start it under root/Administrator of your system):

> `initdb must be run as the user that will own the server process, because the server needs to have access to the files and directories that initdb creates. Since the server cannot be run as root, you must not run initdb as root either. (It will in fact refuse to do so.)`
  ([link](http://www.postgresql.org/docs/9.5/static/app-initdb.html)).

  However some users have launched it successfully on Windows under Administrator, so you can try anyway.

### Supported Versions

* 19.0, 18.7, 17.12, 16.16, 15.20: on Mac OS X and Windows 64 bit
* `PRODUCTION` selects 18.7. Older versions remain deprecated aliases.
* any custom version
