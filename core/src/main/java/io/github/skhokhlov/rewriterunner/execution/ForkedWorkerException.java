package io.github.skhokhlov.rewriterunner.execution;

import io.github.skhokhlov.rewriterunner.ExecutorAttempt;

/**
 * A terminal worker error that carries a sanitized executor attempt for diagnostics.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public final class ForkedWorkerException extends IllegalStateException {
    private final ExecutorAttempt attempt;

    public ForkedWorkerException(ExecutorAttempt attempt) {
        super(attempt.message() != null ? attempt.message() : "LST worker failed");
        this.attempt = attempt;
    }

    public ExecutorAttempt getAttempt() {
        return attempt;
    }
}
