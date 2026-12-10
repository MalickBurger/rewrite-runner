package io.github.skhokhlov.rewriterunner;

/**
 * Controls where rewrite-runner performs post-plugin Lossless Semantic Tree work.
 *
 * <p>{@link #FORKED} is the default: the coordinator remains small while recipe resolution,
 * parsing, and application run in a short-lived worker JVM. {@link #IN_PROCESS} is an explicit
 * compatibility mode for library callers that need rich OpenRewrite {@link org.openrewrite.Result}
 * objects or use a custom change writer.
 */
public enum ExecutionMode {
    FORKED,
    IN_PROCESS;

    /** Parse the YAML/CLI spelling used in public configuration. */
    public static ExecutionMode parse(String value) {
        String normalized = value.strip().replace('-', '_');
        for (ExecutionMode mode : values()) {
            if (mode.name().equalsIgnoreCase(normalized)) {
                return mode;
            }
        }
        throw new IllegalArgumentException(
                "execution mode must be 'forked' or 'in-process', not '" + value + "'");
    }
}
