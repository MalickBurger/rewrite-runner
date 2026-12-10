package io.github.skhokhlov.rewriterunner.execution;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Internal API: not part of the supported library surface. */
public record WorkerOutcomePayload(
        Map<String, String> rawDiffs,
        List<String> changedFiles,
        WorkerDiagnosticsPayload diagnostics) {
    public WorkerOutcomePayload {
        // NOTE(java-port): Kotlin's non-null properties made Jackson fail the read when a
        // required field was absent; these checks keep that a read-time failure.
        Objects.requireNonNull(rawDiffs, "rawDiffs");
        Objects.requireNonNull(changedFiles, "changedFiles");
        Objects.requireNonNull(diagnostics, "diagnostics");
    }
}
