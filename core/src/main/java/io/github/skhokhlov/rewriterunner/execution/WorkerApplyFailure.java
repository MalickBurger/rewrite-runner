package io.github.skhokhlov.rewriterunner.execution;

import java.util.Objects;

/** Internal API: not part of the supported library surface. */
public record WorkerApplyFailure(String kind, String path, String cause) {
    public WorkerApplyFailure {
        // NOTE(java-port): Kotlin's non-null properties made Jackson fail the read when a
        // required field was absent; these checks keep that a read-time failure.
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(cause, "cause");
    }
}
