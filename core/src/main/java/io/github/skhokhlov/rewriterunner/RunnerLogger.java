package io.github.skhokhlov.rewriterunner;

import org.jspecify.annotations.Nullable;

public interface RunnerLogger {
    void lifecycle(String message);

    void info(String message);

    void debug(String message);

    void warn(String message);

    void error(String message, @Nullable Throwable cause);

    default void error(String message) {
        error(message, null);
    }
}
