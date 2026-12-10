package io.github.skhokhlov.rewriterunner;

import org.jspecify.annotations.Nullable;

public final class NoOpRunnerLogger implements RunnerLogger {
    public static final NoOpRunnerLogger INSTANCE = new NoOpRunnerLogger();

    private NoOpRunnerLogger() {}

    @Override
    public void lifecycle(String message) {}

    @Override
    public void info(String message) {}

    @Override
    public void debug(String message) {}

    @Override
    public void warn(String message) {}

    @Override
    public void error(String message, @Nullable Throwable cause) {}
}
