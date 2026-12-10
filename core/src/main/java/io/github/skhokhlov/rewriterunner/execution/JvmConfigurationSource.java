package io.github.skhokhlov.rewriterunner.execution;

/** Where a runner-owned executor's effective JVM policy originated. */
public enum JvmConfigurationSource {
    RUNNER,
    PROJECT,
    ENVIRONMENT,
    AUTOMATIC,
    TOOL_DEFAULT
}
