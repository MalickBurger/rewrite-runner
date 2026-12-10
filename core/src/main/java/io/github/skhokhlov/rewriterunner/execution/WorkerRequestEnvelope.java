package io.github.skhokhlov.rewriterunner.execution;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;

import org.jspecify.annotations.Nullable;

import java.util.Objects;

/** Internal API: not part of the supported library surface. */
public record WorkerRequestEnvelope(int protocolVersion, WorkerRequestPayload request) {
    public WorkerRequestEnvelope {
        // NOTE(java-port): Kotlin's non-null properties made Jackson fail the read when a
        // required field was absent; these checks keep that a read-time failure.
        Objects.requireNonNull(request, "request");
    }

    /** Default {@code protocolVersion}: {@link WorkerProtocol#WORKER_PROTOCOL_VERSION}. */
    public WorkerRequestEnvelope(WorkerRequestPayload request) {
        this(WorkerProtocol.WORKER_PROTOCOL_VERSION, request);
    }

    /**
     * JSON binding entry point. An absent {@code protocolVersion} takes the Kotlin default rather
     * than the primitive {@code 0}.
     */
    @JsonCreator
    static WorkerRequestEnvelope fromJson(
            @JsonProperty("protocolVersion") @Nullable Integer protocolVersion,
            @JsonProperty("request") WorkerRequestPayload request) {
        return new WorkerRequestEnvelope(
                protocolVersion != null ? protocolVersion : WorkerProtocol.WORKER_PROTOCOL_VERSION,
                request);
    }
}
