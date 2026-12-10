package io.github.skhokhlov.rewriterunner.cli;

import io.github.skhokhlov.rewriterunner.ExecutionMode;
import io.github.skhokhlov.rewriterunner.RewriteRunner;
import io.github.skhokhlov.rewriterunner.RunResult;
import io.github.skhokhlov.rewriterunner.apply.ApplyFailure;
import io.github.skhokhlov.rewriterunner.apply.WriteOutcome;
import io.github.skhokhlov.rewriterunner.config.DurationParser;
import io.github.skhokhlov.rewriterunner.output.OutputMode;
import io.github.skhokhlov.rewriterunner.output.ResultFormatter;

import org.jspecify.annotations.Nullable;

import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.ITypeConverter;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;

// NOTE(java-port): picocli injects the annotated fields reflectively; the Kotlin public properties
// are exposed as getX() accessors, and the Kotlin `lateinit var`s are @Nullable fields whose
// accessor throws IllegalStateException until picocli has set them.
@Command(
        name = "run",
        description = "Run an OpenRewrite recipe against a local project directory.",
        mixinStandardHelpOptions = true)
public final class RunCommand implements Callable<Integer> {
    @Spec private @Nullable CommandSpec spec;

    @Option(
            names = {"--project-dir", "-p"},
            description =
                    "Path to the project directory to refactor. Defaults to current directory.",
            defaultValue = ".")
    private @Nullable Path projectDir;

    @Option(
            names = {"--active-recipe", "-r"},
            description = "Fully-qualified name of the recipe to activate.",
            required = true)
    private @Nullable String activeRecipe;

    @Option(
            names = {"--recipe-artifact"},
            description = {
                "Maven coordinate of a recipe JAR to load (e.g."
                        + " org.openrewrite.recipe:rewrite-spring:LATEST).",
                "May be specified multiple times."
            })
    private List<String> recipeArtifacts = List.of();

    @Option(
            names = {"--rewrite-config"},
            description = "Path to rewrite.yaml. Defaults to <project-dir>/rewrite.yaml.")
    private @Nullable Path rewriteConfig = null;

    @Option(
            names = {"--output", "-o"},
            description = "Output mode: diff (default), files, or report.",
            defaultValue = "DIFF",
            converter = OutputModeConverter.class)
    private @Nullable OutputMode outputMode;

    @Option(
            names = {"--cache-dir"},
            description =
                    "Directory for caching downloaded JARs. Defaults to ~/.rewriterunner/cache.")
    private @Nullable Path cacheDir = null;

    @Option(
            names = {"--config"},
            description = {
                "Path to tool config file (rewriterunner.yml).",
                "Defaults: <project-dir>/rewriterunner.yml, then"
                        + " ~/.rewriterunner/rewriterunner.yml."
            })
    private @Nullable Path configFile = null;

    @Option(
            names = {"--dry-run"},
            description = "Parse and run recipe but do not write changes to disk.")
    private boolean dryRun = false;

    @Option(
            names = {"--skip-plugin-run"},
            description = "Skip plugin-first execution; use full LST pipeline directly.")
    private boolean skipPluginRun = false;

    @Option(
            names = {"--info"},
            description = "Enable INFO-level logging (default).")
    private boolean infoLogging = false;

    @Option(
            names = {"--debug"},
            description = "Enable DEBUG-level logging for verbose output.")
    private boolean debugLogging = false;

    @Option(
            names = {"--exclude-paths"},
            description = {
                "Comma-separated glob patterns of files to skip (e.g. '**/generated/**,**/*.md').",
                "Forwarded to the OpenRewrite Gradle/Maven plugin and to the LST fallback pipeline."
            },
            split = ",")
    private List<String> excludePaths = List.of();

    @Option(
            names = {"--plain-text-masks"},
            description = {
                "Comma-separated glob patterns of otherwise-unhandled files to parse as plain"
                        + " text.",
                "Replaces the built-in default mask list when specified."
            },
            split = ",")
    private List<String> plainTextMasks = List.of();

    @Option(
            names = {"--plugin-jvm-args"},
            hidden = true,
            split = ",")
    private List<String> pluginJvmArgs = List.of();

    @Option(
            names = {"--execution-mode"},
            description = "Post-plugin LST mode: forked (default) or in-process.",
            converter = ExecutionModeConverter.class)
    private @Nullable ExecutionMode executionMode = null;

    @Option(
            names = {"--executor-jvm-arg"},
            description = {
                "JVM argument shared by runner-owned executors; may be repeated.",
                "Use --executor-jvm-arg=-Xmx6g when the value starts with '-'."
            })
    private @Nullable List<String> executorJvmArgs = null;

    @Option(
            names = {"--plugin-jvm-arg"},
            description = {
                "JVM argument appended for the official Gradle/Maven plugin executor; may be"
                        + " repeated.",
                "Use --plugin-jvm-arg=-XX:MaxMetaspaceSize=1g for values beginning with '-'."
            })
    private @Nullable List<String> pluginExecutorJvmArgs = null;

    @Option(
            names = {"--lst-worker-jvm-arg"},
            description = {
                "JVM argument appended for the forked LST worker; may be repeated.",
                "Use --lst-worker-jvm-arg=-Xmx6g for values beginning with '-'."
            })
    private @Nullable List<String> lstWorkerJvmArgs = null;

    @Option(
            names = {"--lst-worker-timeout"},
            description = "Optional whole-worker timeout, for example 30m or PT30M.",
            converter = DurationConverter.class)
    private @Nullable Duration lstWorkerTimeout = null;

    @Option(
            names = {"--no-maven-central"},
            description =
                    "Disable runner-added Maven Central. "
                            + "Maven project/settings repositories remain active.")
    private boolean noMavenCentral = false;

    @Option(
            names = {"--artifact-download-threads", "--download-threads"},
            description = "Number of parallel artifact download threads. Defaults to 5.")
    private @Nullable Integer downloadThreads = null;

    @Option(
            names = {"--subprocess-run-timeout"},
            description = {
                "Timeout for build-tool subprocesses in the fallback LST pipeline.",
                "Use values like 120s, 10m, or PT2M. Defaults to 120s."
            },
            converter = DurationConverter.class)
    private @Nullable Duration processTimeout = null;

    @Option(
            names = {"--plugin-run-timeout"},
            description = {
                "Timeout for plugin-first Gradle/Maven invocations.",
                "Use values like 10m, 600s, or PT10M. Defaults to 10m."
            },
            converter = DurationConverter.class)
    private @Nullable Duration pluginTimeout = null;

    @Option(
            names = {"--artifact-resolver-connect-timeout", "--resolver-connect-timeout"},
            description = {
                "TCP connection timeout for Maven Resolver downloads.",
                "Use values like 30s, 30000ms, or PT30S. Defaults to 30s."
            },
            converter = DurationConverter.class)
    private @Nullable Duration resolverConnectTimeout = null;

    @Option(
            names = {"--artifact-resolver-request-timeout", "--resolver-request-timeout"},
            description = {
                "Socket read/request timeout for Maven Resolver downloads.",
                "Use values like 60s, 1m, or PT1M. Defaults to 60s."
            },
            converter = DurationConverter.class)
    private @Nullable Duration resolverRequestTimeout = null;

    @Override
    public Integer call() {
        LogbackRunnerLogger logger =
                new LogbackRunnerLogger(infoLogging || debugLogging, debugLogging);

        try {
            if (!pluginJvmArgs.isEmpty()) {
                throw new IllegalArgumentException(
                        "--plugin-jvm-args was removed; use --plugin-jvm-arg instead");
            }
            RewriteRunner.Builder builder =
                    RewriteRunner.builder()
                            .projectDir(getProjectDir())
                            .activeRecipe(getActiveRecipe())
                            .recipeArtifacts(recipeArtifacts)
                            .dryRun(dryRun)
                            .skipPluginRun(skipPluginRun)
                            .excludePaths(excludePaths)
                            .plainTextMasks(plainTextMasks)
                            .logger(logger);
            if (rewriteConfig != null) {
                builder.rewriteConfig(rewriteConfig);
            }
            if (cacheDir != null) {
                builder.cacheDir(cacheDir);
            }
            if (configFile != null) {
                builder.configFile(configFile);
            }
            if (noMavenCentral) {
                builder.includeMavenCentral(false);
            }
            if (downloadThreads != null) {
                builder.artifactDownloadThreads(downloadThreads);
            }
            if (processTimeout != null) {
                builder.subprocessRunTimeout(processTimeout);
            }
            if (pluginTimeout != null) {
                builder.pluginRunTimeout(pluginTimeout);
            }
            if (resolverConnectTimeout != null) {
                builder.artifactResolverConnectTimeout(resolverConnectTimeout);
            }
            if (resolverRequestTimeout != null) {
                builder.artifactResolverRequestTimeout(resolverRequestTimeout);
            }
            if (executionMode != null) {
                builder.executionMode(executionMode);
            }
            if (executorJvmArgs != null) {
                builder.executorJvmArgs(executorJvmArgs);
            }
            if (pluginExecutorJvmArgs != null) {
                builder.pluginExecutorJvmArgs(pluginExecutorJvmArgs);
            }
            if (lstWorkerJvmArgs != null) {
                builder.lstWorkerJvmArgs(lstWorkerJvmArgs);
            }
            if (lstWorkerTimeout != null) {
                builder.lstWorkerTimeout(lstWorkerTimeout);
            }

            RunResult runResult = builder.build().run();

            new ResultFormatter(getOutputMode(), getSpec().commandLine().getOut())
                    .format(runResult);

            if (runResult.executionDiagnostics().writeOutcome().failed()) {
                printWriteFailures(runResult.executionDiagnostics().writeOutcome());
            }

            return exitCodeFor(runResult);
        } catch (IllegalArgumentException e) {
            // User-configuration errors (wrong recipe name, missing artifact, bad project path, …).
            // Show a plain one-line message — stack traces belong in debug logs, not on stderr.
            getSpec().commandLine().getErr().println("ERROR: " + messageOrSimpleName(e));
            getSpec().commandLine().getErr().flush();
            return 1;
        } catch (Throwable e) {
            getSpec().commandLine().getErr().println("ERROR: " + messageOrSimpleName(e));
            getSpec().commandLine().getErr().flush();
            logger.error("Unhandled exception: " + stackTraceToString(e));
            return 1;
        }
    }

    private void printWriteFailures(WriteOutcome outcome) {
        PrintWriter err = getSpec().commandLine().getErr();
        err.println(
                "ERROR: " + outcome.failures().size() + " change(s) could not be applied to disk:");
        for (ApplyFailure failure : outcome.failures()) {
            err.println("  " + failure.path() + ": " + failure.cause());
        }
        err.flush();
    }

    /**
     * Was the Kotlin top-level {@code internal fun exitCodeFor} of {@code RunCommand.kt}.
     *
     * <p>Internal API: not part of the supported library surface.
     */
    public static int exitCodeFor(RunResult result) {
        return result.executionDiagnostics().writeOutcome().failed() ? 1 : 0;
    }

    // NOTE(java-port): Kotlin's `e.message ?: e.javaClass.simpleName`.
    private static String messageOrSimpleName(Throwable e) {
        String message = e.getMessage();
        return message != null ? message : e.getClass().getSimpleName();
    }

    // NOTE(java-port): Kotlin's `Throwable.stackTraceToString()`.
    private static String stackTraceToString(Throwable e) {
        StringWriter writer = new StringWriter();
        PrintWriter printWriter = new PrintWriter(writer);
        e.printStackTrace(printWriter);
        printWriter.flush();
        return writer.toString();
    }

    public CommandSpec getSpec() {
        CommandSpec value = spec;
        if (value == null) {
            throw new IllegalStateException("spec has not been initialized");
        }
        return value;
    }

    public Path getProjectDir() {
        Path value = projectDir;
        if (value == null) {
            throw new IllegalStateException("projectDir has not been initialized");
        }
        return value;
    }

    public String getActiveRecipe() {
        String value = activeRecipe;
        if (value == null) {
            throw new IllegalStateException("activeRecipe has not been initialized");
        }
        return value;
    }

    public List<String> getRecipeArtifacts() {
        return recipeArtifacts;
    }

    public @Nullable Path getRewriteConfig() {
        return rewriteConfig;
    }

    public OutputMode getOutputMode() {
        OutputMode value = outputMode;
        if (value == null) {
            throw new IllegalStateException("outputMode has not been initialized");
        }
        return value;
    }

    public @Nullable Path getCacheDir() {
        return cacheDir;
    }

    public @Nullable Path getConfigFile() {
        return configFile;
    }

    public boolean getDryRun() {
        return dryRun;
    }

    public boolean getSkipPluginRun() {
        return skipPluginRun;
    }

    public boolean getInfoLogging() {
        return infoLogging;
    }

    public boolean getDebugLogging() {
        return debugLogging;
    }

    public List<String> getExcludePaths() {
        return excludePaths;
    }

    public List<String> getPlainTextMasks() {
        return plainTextMasks;
    }

    public List<String> getPluginJvmArgs() {
        return pluginJvmArgs;
    }

    public @Nullable ExecutionMode getExecutionMode() {
        return executionMode;
    }

    public @Nullable List<String> getExecutorJvmArgs() {
        return executorJvmArgs;
    }

    public @Nullable List<String> getPluginExecutorJvmArgs() {
        return pluginExecutorJvmArgs;
    }

    public @Nullable List<String> getLstWorkerJvmArgs() {
        return lstWorkerJvmArgs;
    }

    public @Nullable Duration getLstWorkerTimeout() {
        return lstWorkerTimeout;
    }

    public boolean getNoMavenCentral() {
        return noMavenCentral;
    }

    public @Nullable Integer getDownloadThreads() {
        return downloadThreads;
    }

    public @Nullable Duration getProcessTimeout() {
        return processTimeout;
    }

    public @Nullable Duration getPluginTimeout() {
        return pluginTimeout;
    }

    public @Nullable Duration getResolverConnectTimeout() {
        return resolverConnectTimeout;
    }

    public @Nullable Duration getResolverRequestTimeout() {
        return resolverRequestTimeout;
    }

    /** Case-insensitive converter so both "diff" and "DIFF" are accepted on the CLI. */
    private static final class OutputModeConverter implements ITypeConverter<OutputMode> {
        @Override
        public OutputMode convert(String value) {
            for (OutputMode mode : OutputMode.values()) {
                if (mode.name().equalsIgnoreCase(value)) {
                    return mode;
                }
            }
            List<String> names = new ArrayList<>();
            for (OutputMode mode : OutputMode.values()) {
                names.add(mode.name().toLowerCase(Locale.ROOT));
            }
            throw new CommandLine.TypeConversionException(
                    "Unknown output mode '"
                            + value
                            + "'. Valid values: "
                            + String.join(", ", names));
        }
    }

    private static final class DurationConverter implements ITypeConverter<Duration> {
        @Override
        public Duration convert(String value) {
            try {
                return DurationParser.parse(value);
            } catch (IllegalArgumentException e) {
                throw new CommandLine.TypeConversionException(e.getMessage());
            }
        }
    }

    private static final class ExecutionModeConverter implements ITypeConverter<ExecutionMode> {
        @Override
        public ExecutionMode convert(String value) {
            try {
                return ExecutionMode.parse(value);
            } catch (IllegalArgumentException e) {
                throw new CommandLine.TypeConversionException(e.getMessage());
            }
        }
    }
}
