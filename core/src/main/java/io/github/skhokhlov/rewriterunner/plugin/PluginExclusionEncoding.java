package io.github.skhokhlov.rewriterunner.plugin;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Encodes {@code --exclude-paths} globs into each build tool's native Stage 0 plugin syntax.
 *
 * <p>The two formats are not unifiable into one representation — Gradle takes a list of DSL
 * statements, Maven a single CSV property value — but each format previously had its own ad hoc,
 * untested inline implementation duplicated across {@link GradlePluginStrategy} and {@link
 * MavenPluginStrategy}. This gives each format one implementation and one set of tests.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public final class PluginExclusionEncoding {
    private PluginExclusionEncoding() {}

    /**
     * Escapes a string for embedding in a Groovy double-quoted string literal (backslash, double
     * quote, and {@code $} for GString interpolation). Shared by {@link PluginExclusionEncoding}
     * and by {@link GradlePluginStrategy}'s other Groovy string literals (recipe names, paths,
     * repository credentials).
     *
     * <p>Internal API: not part of the supported library surface.
     */
    public static String groovyString(String receiver) {
        return receiver.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$");
    }

    /**
     * One {@code exclusion("<escaped glob>")} DSL line per glob, for the {@code rootProject {
     * rewrite { } }} block of the Gradle init script. Whether that block's placement reaches
     * subproject files is a separate concern (see issue #182) — this function only encodes the glob
     * text.
     */
    public static List<String> gradleDsl(List<String> excludePaths) {
        List<String> lines = new ArrayList<>(excludePaths.size());
        for (String path : excludePaths) {
            lines.add("exclusion(\"" + groovyString(path) + "\")");
        }
        return lines;
    }

    /**
     * A comma-joined {@code -Drewrite.exclusions=<csv>} value, or {@code null} when {@code
     * excludePaths} is empty. Globs are not escaped: a glob using comma-alternation (e.g. {@code
     * src/{main,test}/x}) is corrupted by this join — a known limitation tracked separately as
     * issue #183, not fixed here.
     */
    public static @Nullable String mavenCsv(List<String> excludePaths) {
        if (excludePaths.isEmpty()) {
            return null;
        }
        return String.join(",", excludePaths);
    }
}
