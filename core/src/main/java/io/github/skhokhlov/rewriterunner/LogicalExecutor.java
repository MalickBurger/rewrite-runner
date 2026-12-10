package io.github.skhokhlov.rewriterunner;

/** Logical process responsible for an execution attempt. */
public enum LogicalExecutor {
    GRADLE_PLUGIN,
    MAVEN_PLUGIN,
    LST_WORKER
}
