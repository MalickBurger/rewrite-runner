package io.github.skhokhlov.rewriterunner;

/** A compact phase label for a runner-owned executor attempt. */
public enum ExecutorPhase {
    PLUGIN_DRY_RUN,
    PLUGIN_APPLY,
    FULL_FALLBACK,
    SPECIALIZED_ONLY
}
