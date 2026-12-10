package io.github.skhokhlov.rewriterunner.execution;

import java.util.List;
import java.util.Objects;

/** Internal API: not part of the supported library surface. */
public record WorkerHandshake(
        int protocolVersion,
        long processId,
        String javaVersion,
        long maximumHeapBytes,
        List<String> scopes) {
    public WorkerHandshake {
        // NOTE(java-port): Kotlin's non-null properties made Jackson fail the read when a
        // required field was absent; these checks keep that a read-time failure.
        Objects.requireNonNull(javaVersion, "javaVersion");
        Objects.requireNonNull(scopes, "scopes");
    }
}
