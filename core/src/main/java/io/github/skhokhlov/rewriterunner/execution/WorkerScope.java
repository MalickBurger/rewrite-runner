package io.github.skhokhlov.rewriterunner.execution;

/**
 * The two domain scopes that can be delegated after the official plugin attempt.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public enum WorkerScope {
    FULL_FALLBACK,
    SPECIALIZED_ONLY
}
