package io.github.skhokhlov.rewriterunner.execution;

import org.jspecify.annotations.Nullable;

import java.util.Objects;

/** Internal API: not part of the supported library surface. */
public record WorkerEvent(
        String type, @Nullable WorkerHandshake payload, @Nullable String message) {
    public WorkerEvent {
        // NOTE(java-port): Kotlin's non-null properties made Jackson fail the read when a
        // required field was absent; these checks keep that a read-time failure.
        Objects.requireNonNull(type, "type");
    }

    /** Default {@code message}: {@code null}. */
    public WorkerEvent(String type, @Nullable WorkerHandshake payload) {
        this(type, payload, null);
    }
}
