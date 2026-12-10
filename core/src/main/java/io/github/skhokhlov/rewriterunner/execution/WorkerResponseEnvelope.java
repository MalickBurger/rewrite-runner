package io.github.skhokhlov.rewriterunner.execution;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;

import org.jspecify.annotations.Nullable;

import java.util.Objects;

/** Internal API: not part of the supported library surface. */
public record WorkerResponseEnvelope(
        int protocolVersion,
        String requestId,
        boolean success,
        @Nullable WorkerOutcomePayload outcome,
        @Nullable String message) {
    public WorkerResponseEnvelope {
        // NOTE(java-port): Kotlin's non-null properties made Jackson fail the read when a
        // required field was absent; these checks keep that a read-time failure.
        Objects.requireNonNull(requestId, "requestId");
    }

    /** Default {@code protocolVersion}: {@link WorkerProtocol#WORKER_PROTOCOL_VERSION}. */
    public WorkerResponseEnvelope(
            String requestId,
            boolean success,
            @Nullable WorkerOutcomePayload outcome,
            @Nullable String message) {
        this(WorkerProtocol.WORKER_PROTOCOL_VERSION, requestId, success, outcome, message);
    }

    /** Default {@code protocolVersion}, no {@code message}. */
    public WorkerResponseEnvelope(
            String requestId, boolean success, @Nullable WorkerOutcomePayload outcome) {
        this(WorkerProtocol.WORKER_PROTOCOL_VERSION, requestId, success, outcome, null);
    }

    /**
     * JSON binding entry point. An absent {@code protocolVersion} takes the Kotlin default rather
     * than the primitive {@code 0}.
     */
    @JsonCreator
    static WorkerResponseEnvelope fromJson(
            @JsonProperty("protocolVersion") @Nullable Integer protocolVersion,
            @JsonProperty("requestId") String requestId,
            @JsonProperty("success") boolean success,
            @JsonProperty("outcome") @Nullable WorkerOutcomePayload outcome,
            @JsonProperty("message") @Nullable String message) {
        return new WorkerResponseEnvelope(
                protocolVersion != null ? protocolVersion : WorkerProtocol.WORKER_PROTOCOL_VERSION,
                requestId,
                success,
                outcome,
                message);
    }
}
