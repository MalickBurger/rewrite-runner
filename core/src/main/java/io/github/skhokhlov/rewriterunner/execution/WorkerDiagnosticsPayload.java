package io.github.skhokhlov.rewriterunner.execution;

import io.github.skhokhlov.rewriterunner.ParseFailure;

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/** Internal API: not part of the supported library surface. */
public record WorkerDiagnosticsPayload(
        @Nullable String stageUsed,
        int resolvedJarCount,
        List<ParseFailure> parseFailures,
        @Nullable Integer parsedFileCount,
        @Nullable Long estimatedTimeSavedMillis,
        List<WorkerAppliedChange> writeSuccesses,
        List<WorkerApplyFailure> writeFailures) {
    public WorkerDiagnosticsPayload {
        // NOTE(java-port): Kotlin's non-null properties made Jackson fail the read when a
        // required field was absent; these checks keep that a read-time failure.
        Objects.requireNonNull(parseFailures, "parseFailures");
        Objects.requireNonNull(writeSuccesses, "writeSuccesses");
        Objects.requireNonNull(writeFailures, "writeFailures");
    }
}
