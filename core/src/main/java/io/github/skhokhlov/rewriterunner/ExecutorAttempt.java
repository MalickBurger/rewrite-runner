package io.github.skhokhlov.rewriterunner;

import io.github.skhokhlov.rewriterunner.execution.JvmConfigurationSource;

import org.jspecify.annotations.Nullable;

/**
 * Serializable, sanitized record of a process attempt. It deliberately contains no raw command,
 * arbitrary JVM flags, credentials, or absolute host paths.
 */
public record ExecutorAttempt(
        LogicalExecutor executor,
        ExecutorPhase phase,
        String workingDirectory,
        @Nullable Long processId,
        JvmConfigurationSource jvmConfigurationSource,
        @Nullable Long requestedMaximumHeapBytes,
        @Nullable Long observedMaximumHeapBytes,
        long durationMillis,
        ExecutorOutcome outcome,
        @Nullable Integer exitCode,
        @Nullable String message) {}
