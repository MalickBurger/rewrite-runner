package io.github.skhokhlov.rewriterunner.plugin;

import io.github.skhokhlov.rewriterunner.ExecutorOutcome;
import io.github.skhokhlov.rewriterunner.ExecutorPhase;
import io.github.skhokhlov.rewriterunner.LogicalExecutor;

import org.jspecify.annotations.Nullable;

/**
 * One actual build-tool process launched by Stage 0. Kept separate from {@link PluginRunResult} so
 * a Gradle-to-Maven fallback and an apply run retain every process rather than being collapsed into
 * one inferred diagnostic record.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public record PluginProcessAttempt(
        LogicalExecutor executor,
        ExecutorPhase phase,
        String workingDirectory,
        long durationMillis,
        ExecutorOutcome outcome,
        @Nullable Integer exitCode,
        @Nullable String message) {
    public PluginProcessAttempt(
            LogicalExecutor executor,
            ExecutorPhase phase,
            String workingDirectory,
            long durationMillis,
            ExecutorOutcome outcome,
            @Nullable Integer exitCode) {
        this(executor, phase, workingDirectory, durationMillis, outcome, exitCode, null);
    }
}
