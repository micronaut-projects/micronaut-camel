package io.micronaut.camel.component.redis;

import org.testcontainers.containers.GenericContainer;

import java.io.IOException;

/**
 * A Redis server for the tests.
 */
final class RedisContainer extends GenericContainer<RedisContainer> {

    RedisContainer(String... arguments) {
        super("redis:7.4-alpine");
        withExposedPorts(6379);
        if (arguments.length > 0) {
            withCommand(arguments);
        }
    }

    String uri() {
        return "redis://" + getHost() + ":" + getMappedPort(6379);
    }

    String cli(String... arguments) throws IOException, InterruptedException {
        String[] command = new String[arguments.length + 1];
        command[0] = "redis-cli";
        System.arraycopy(arguments, 0, command, 1, arguments.length);
        ExecResult result = execInContainer(command);
        if (result.getExitCode() != 0 || result.getStdout().startsWith("ERR")) {
            throw new IllegalStateException("redis-cli failed: " + result.getStdout() + result.getStderr());
        }
        return result.getStdout().trim();
    }
}
