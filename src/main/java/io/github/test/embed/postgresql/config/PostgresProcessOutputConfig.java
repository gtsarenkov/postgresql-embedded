package io.github.test.embed.postgresql.config;

import de.flapdoodle.embed.process.config.io.ProcessOutput;
import io.github.test.embed.postgresql.Command;

/**
 * @author <a href='mailto:alexey@zhokhov.com'>Alexey Zhokhov</a>
 */
public class PostgresProcessOutputConfig {

    private PostgresProcessOutputConfig() {}

    public static ProcessOutput getDefaultInstance(Command command) {
        return ProcessOutput.namedConsole (command.commandName());
    }

    public static ProcessOutput getInstance(Command command, org.slf4j.Logger logger) {
        return ProcessOutput.named (command.commandName(), logger);
    }

}
