package io.github.skhokhlov.rewriterunner;

import java.util.List;
import java.util.Map;

/** A tokenized worker command and a narrow environment delta. */
public record WorkerCommand(List<String> command, Map<String, String> environment) {
    public WorkerCommand {
        if (command.isEmpty()) {
            throw new IllegalArgumentException("worker command must contain an executable");
        }
    }

    public WorkerCommand(List<String> command) {
        this(command, Map.of());
    }

    public WorkerCommand withEnvironment(Map<String, String> environment) {
        return new WorkerCommand(command, environment);
    }
}
