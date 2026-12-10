package io.github.skhokhlov.rewriterunner.output;

/**
 * The three output modes supported by {@link ResultFormatter}.
 *
 * <ul>
 *   <li>{@link #DIFF}: Print a unified diff for each changed file to stdout.
 *   <li>{@link #FILES}: Print one changed file path per line to stdout.
 *   <li>{@link #REPORT}: Write a structured JSON file ({@code openrewrite-report.json}) to the
 *       report directory.
 * </ul>
 */
public enum OutputMode {
    DIFF,
    FILES,
    REPORT
}
