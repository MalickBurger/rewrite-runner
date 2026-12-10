package io.github.skhokhlov.rewriterunner;

/** Terminal status of a runner-owned executor attempt. */
public enum ExecutorOutcome {
    SUCCESS,
    NO_CHANGES,
    FAILED,
    START_FAILURE,
    TIMEOUT,
    LIKELY_OOM,
    CONFIRMED_HEAP_OOM,
    PROTOCOL_FAILURE
}
