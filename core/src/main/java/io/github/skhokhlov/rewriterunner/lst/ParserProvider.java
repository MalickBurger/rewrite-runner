package io.github.skhokhlov.rewriterunner.lst;

import org.openrewrite.Parser;

import java.util.Map;

/**
 * Creates a parser in the execution JVM. Implementations must be public classes with a public
 * no-argument constructor and available on the worker runtime classpath (also in forked mode).
 * Instances and parsers are created per LST build; no live parser is transported to the worker.
 */
public interface ParserProvider {
    /** Defaults used only when an application explicitly registers this provider. */
    default ParserFileSelection defaultSelection() {
        return new ParserFileSelection();
    }

    /**
     * Whether files assigned to this provider need the existing JVM classpath resolution stages.
     */
    default boolean requiresClasspath() {
        return false;
    }

    /** Construct the parser; {@code options} are application-defined string settings. */
    Parser create(ParserContext context, Map<String, String> options);
}
