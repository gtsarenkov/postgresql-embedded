package io.github.test.embed.postgresql;

public enum Command {
    Postgres("postgres"),
    InitDb("initdb"),
    CreateDb("createdb"),
    PgCtl("pg_ctl"),
    Psql("psql"),
    PgDump("pg_dump"),
    PgRestore("pg_restore"),
    Createuser("createuser");

    private final String commandName;

    Command(String commandName) {
        this.commandName = commandName;
    }

    public String commandName() {
        return commandName;
    }
}
