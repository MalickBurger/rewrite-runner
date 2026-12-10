package io.github.skhokhlov.rewriterunner.execution;

import io.github.skhokhlov.rewriterunner.Unchecked;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Applies the documented precedence rules without attempting to rewrite arbitrary JVM flags.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public final class JvmArgumentPolicy {
    private static final List<String> EXTERNAL_VARIABLES =
            List.of("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS");

    private static final Pattern HEAP_BYTES = Pattern.compile("^(\\d+)([kKmMgGtT]?)$");

    private JvmArgumentPolicy() {}

    /**
     * Defaults: {@code environment = System.getenv()}, {@code totalMemoryBytes =
     * AutomaticHeapSizer.detectedTotalMemory()}.
     */
    public static EffectiveJvmArguments forWorker(List<String> shared, List<String> specific) {
        return forWorker(
                shared, specific, System.getenv(), AutomaticHeapSizer.detectedTotalMemory());
    }

    /** Default: {@code environment = System.getenv()}. */
    public static EffectiveJvmArguments forWorker(
            List<String> shared, List<String> specific, @Nullable Long totalMemoryBytes) {
        return forWorker(shared, specific, System.getenv(), totalMemoryBytes);
    }

    public static EffectiveJvmArguments forWorker(
            List<String> shared,
            List<String> specific,
            Map<String, String> environment,
            @Nullable Long totalMemoryBytes) {
        return resolve(concat(shared, specific), false, environment, totalMemoryBytes);
    }

    /**
     * Defaults: {@code environment = System.getenv()}, {@code totalMemoryBytes =
     * AutomaticHeapSizer.detectedTotalMemory()}.
     */
    public static EffectiveJvmArguments forPlugin(
            Path projectDir, boolean isGradle, List<String> shared, List<String> specific) {
        return forPlugin(
                projectDir,
                isGradle,
                shared,
                specific,
                System.getenv(),
                AutomaticHeapSizer.detectedTotalMemory());
    }

    public static EffectiveJvmArguments forPlugin(
            Path projectDir,
            boolean isGradle,
            List<String> shared,
            List<String> specific,
            Map<String, String> environment,
            @Nullable Long totalMemoryBytes) {
        return resolve(
                concat(shared, specific),
                hasPluginProjectConfiguration(projectDir, isGradle, environment),
                environment,
                totalMemoryBytes);
    }

    // NOTE(java-port): Kotlin's `shared + specific`.
    private static List<String> concat(List<String> shared, List<String> specific) {
        List<String> runnerArgs = new ArrayList<>(shared.size() + specific.size());
        runnerArgs.addAll(shared);
        runnerArgs.addAll(specific);
        return runnerArgs;
    }

    private static EffectiveJvmArguments resolve(
            List<String> runnerArgs,
            boolean hasProjectConfiguration,
            Map<String, String> environment,
            @Nullable Long totalMemoryBytes) {
        if (!runnerArgs.isEmpty()) {
            return new EffectiveJvmArguments(
                    runnerArgs, JvmConfigurationSource.RUNNER, parseMaximumHeap(runnerArgs));
        }
        for (String it : EXTERNAL_VARIABLES) {
            if (!orEmpty(environment.get(it)).isBlank()) {
                return new EffectiveJvmArguments(
                        List.of(), JvmConfigurationSource.ENVIRONMENT, null);
            }
        }
        if (hasProjectConfiguration) {
            return new EffectiveJvmArguments(List.of(), JvmConfigurationSource.PROJECT, null);
        }
        return AutomaticHeapSizer.automaticArgs(totalMemoryBytes);
    }

    private static String orEmpty(@Nullable String value) {
        return value != null ? value : "";
    }

    private static boolean hasPluginProjectConfiguration(
            Path projectDir, boolean isGradle, Map<String, String> environment) {
        if (isGradle) {
            return (!orEmpty(environment.get("GRADLE_OPTS")).isBlank()
                    || containsGradleJvmArgs(projectDir.resolve("gradle.properties")));
        } else {
            try {
                return (!orEmpty(environment.get("MAVEN_OPTS")).isBlank()
                        || (Files.exists(projectDir.resolve(".mvn/jvm.config"))
                                && !Files.readString(projectDir.resolve(".mvn/jvm.config"))
                                        .isBlank()));
            } catch (IOException e) {
                throw Unchecked.rethrow(e);
            }
        }
    }

    private static boolean containsGradleJvmArgs(Path file) {
        try {
            if (!Files.exists(file)) {
                return false;
            }
            for (String it : Files.readAllLines(file)) {
                if (it.stripLeading().startsWith("org.gradle.jvmargs=")) {
                    return true;
                }
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    public static @Nullable Long parseMaximumHeap(Iterable<String> args) {
        @Nullable String last = null;
        for (String it : args) {
            if (it.startsWith("-Xmx")) {
                last = it;
            }
        }
        if (last == null) {
            return null;
        }
        return parseHeapBytes(last.substring("-Xmx".length()));
    }

    private static @Nullable Long parseHeapBytes(String value) {
        Matcher match = HEAP_BYTES.matcher(value);
        if (!match.matches()) {
            return null;
        }
        long amount;
        try {
            amount = Long.parseLong(match.group(1));
        } catch (NumberFormatException e) {
            return null;
        }
        long multiplier =
                switch (match.group(2).toLowerCase(Locale.ROOT)) {
                    case "k" -> 1024L;
                    case "m" -> 1024L * 1024L;
                    case "g" -> 1024L * 1024L * 1024L;
                    case "t" -> 1024L * 1024L * 1024L * 1024L;
                    default -> 1L;
                };
        try {
            return Math.multiplyExact(amount, multiplier);
        } catch (Exception e) {
            return null;
        }
    }
}
