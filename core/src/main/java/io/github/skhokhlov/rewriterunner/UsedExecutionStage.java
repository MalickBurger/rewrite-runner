package io.github.skhokhlov.rewriterunner;

/** Which path produced the recipe run (and the classpath behind it, when applicable). */
public enum UsedExecutionStage {
    /**
     * Stage 0 — official OpenRewrite Gradle/Maven plugin handled the recipe internally; we never
     * observed the classpath directly.
     */
    PLUGIN,

    /** Stage 1 — project's own build tool extracted the compile classpath. */
    BUILD_TOOL,

    /** Stage 2 — {@code mvn dependency:tree} / {@code gradle dependencies} + Maven Resolver. */
    DEPENDENCY_RESOLUTION,

    /** Stage 3 — static build-file parse + POM traversal via Maven Resolver. */
    DIRECT_PARSE,

    /** Stage 4 — local Maven/Gradle cache scan, no network. */
    LOCAL_REPOSITORY
}
