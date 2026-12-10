package io.github.skhokhlov.rewriterunner.execution;

import io.github.skhokhlov.rewriterunner.ExecutorPhase;

import org.jspecify.annotations.Nullable;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Internal API: not part of the supported library surface. */
public final class WorkerProtocol {
    /** Internal API: not part of the supported library surface. */
    public static final int WORKER_PROTOCOL_VERSION = 2;

    /** Internal API: not part of the supported library surface. */
    public static final String WORKER_EVENT_PREFIX = "@@rewrite-runner-worker@@";

    private static final Pattern SECRET_ASSIGNMENT =
            Pattern.compile("(?i)(password|token|secret)=([^\\s&]+)");

    private static final Pattern URL_CREDENTIALS = Pattern.compile("(?i)(https?://)[^/@\\s]+@");

    private WorkerProtocol() {}

    /**
     * Resolves launcher entries before the worker changes directory, retaining JVM wildcard syntax.
     *
     * <p>Internal API: not part of the supported library surface.
     */
    public static String resolveWorkerClasspath(String classpath, Path coordinatorDirectory) {
        // NOTE(java-port): Kotlin's split(Char) keeps trailing empty entries, hence the -1 limit.
        String[] entries =
                classpath.split(Pattern.quote(String.valueOf(File.pathSeparatorChar)), -1);
        List<String> resolved = new ArrayList<>(entries.length);
        for (String entry : entries) {
            // Strip the wildcard before creating a Path: '*' is not a valid Windows path character.
            boolean wildcard =
                    entry.equals("*")
                            || entry.endsWith("/*")
                            || entry.endsWith(File.separator + "*");
            Path path = Path.of(wildcard ? entry.substring(0, entry.length() - 1) : entry);
            if (path.isAbsolute()) {
                resolved.add(entry);
            } else {
                // Empty entries mean the coordinator's current directory. Avoid normalization so
                // '..' retains its meaning when a classpath traverses a symbolic link.
                String absolute = coordinatorDirectory.resolve(path).toAbsolutePath().toString();
                resolved.add(wildcard ? absolute + File.separator + "*" : absolute);
            }
        }
        return String.join(File.pathSeparator, resolved);
    }

    /** Internal API: not part of the supported library surface. */
    public static ExecutorPhase phaseFor(WorkerScope scope) {
        return switch (scope) {
            case FULL_FALLBACK -> ExecutorPhase.FULL_FALLBACK;
            case SPECIALIZED_ONLY -> ExecutorPhase.SPECIALIZED_ONLY;
        };
    }

    /** Internal API: not part of the supported library surface. */
    public static long elapsedMillis(long startedAt) {
        return (System.nanoTime() - startedAt) / 1_000_000;
    }

    // NOTE(java-port): file-private in Kotlin; package-private here because WorkerMain,
    // ForkedLstExecutor and its BoundedTail all share it.
    static String sanitize(@Nullable String value) {
        String text = value != null ? value : "";
        text = SECRET_ASSIGNMENT.matcher(text).replaceAll("$1=<redacted>");
        return URL_CREDENTIALS.matcher(text).replaceAll("$1<redacted>@");
    }

    // NOTE(java-port): Kotlin's contains(other, ignoreCase = true) compares char by char with
    // upper- then lower-case folding, which is what String.regionMatches(true, ...) does;
    // lower-casing the whole string first would differ for characters such as U+0131.
    static boolean containsIgnoreCase(String text, String other) {
        for (int i = 0; i <= text.length() - other.length(); i++) {
            if (text.regionMatches(true, i, other, 0, other.length())) {
                return true;
            }
        }
        return false;
    }
}
