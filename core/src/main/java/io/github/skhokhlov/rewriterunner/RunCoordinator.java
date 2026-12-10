package io.github.skhokhlov.rewriterunner;

import io.github.skhokhlov.rewriterunner.config.DurationParser;
import io.github.skhokhlov.rewriterunner.config.ExecutionConfig;
import io.github.skhokhlov.rewriterunner.config.RepositoryConfig;
import io.github.skhokhlov.rewriterunner.config.ToolConfig;
import io.github.skhokhlov.rewriterunner.execution.AutomaticHeapSizer;
import io.github.skhokhlov.rewriterunner.execution.EffectiveJvmArguments;
import io.github.skhokhlov.rewriterunner.execution.ForkedPostPluginExecutor;
import io.github.skhokhlov.rewriterunner.execution.ForkedWorkerException;
import io.github.skhokhlov.rewriterunner.execution.InProcessLstExecutor;
import io.github.skhokhlov.rewriterunner.execution.JvmArgumentPolicy;
import io.github.skhokhlov.rewriterunner.execution.JvmConfigurationSource;
import io.github.skhokhlov.rewriterunner.execution.LstExecutionOutcome;
import io.github.skhokhlov.rewriterunner.execution.PostPluginExecutionOutcome;
import io.github.skhokhlov.rewriterunner.execution.PostPluginExecutor;
import io.github.skhokhlov.rewriterunner.execution.ResolvedExecutionRequest;
import io.github.skhokhlov.rewriterunner.execution.WorkerScope;
import io.github.skhokhlov.rewriterunner.lst.ParserRegistration;
import io.github.skhokhlov.rewriterunner.lst.ParserRegistry;
import io.github.skhokhlov.rewriterunner.lst.SpecializedOwnership;
import io.github.skhokhlov.rewriterunner.lst.utils.FileCollector;
import io.github.skhokhlov.rewriterunner.lst.utils.ProcessRunner;
import io.github.skhokhlov.rewriterunner.plugin.PluginProcessAttempt;
import io.github.skhokhlov.rewriterunner.plugin.PluginRecipeRunner;
import io.github.skhokhlov.rewriterunner.plugin.PluginRunResult;

import org.jspecify.annotations.Nullable;

import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Coordinator for one public RewriteRunner invocation. It holds the global fair gate while a plugin
 * attempt and any subsequent LST execution run, so runner-owned heavy sequences never overlap
 * inside one coordinator JVM.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public final class RunCoordinator {
    private static final ReentrantLock EXECUTION_GATE = new ReentrantLock(true);
    private static final int SPECIALIZED_CANDIDATE_WALK_MAX_DEPTH = 12;

    private final RewriteRunner.Builder config;
    private final ParserRegistry parserRegistry;

    /** Default: {@code parserRegistrations = config.parserRegistrations}. */
    public RunCoordinator(RewriteRunner.Builder config) {
        this(config, config.parserRegistrations);
    }

    public RunCoordinator(
            RewriteRunner.Builder config, List<ParserRegistration> parserRegistrations) {
        this.config = config;
        this.parserRegistry = new ParserRegistry(parserRegistrations);
    }

    public RunResult run() {
        EXECUTION_GATE.lock();
        try {
            return runLocked();
        } finally {
            EXECUTION_GATE.unlock();
        }
    }

    // NOTE(java-port): the body of Kotlin's `executionGate.withLock { ... }`.
    private RunResult runLocked() {
        if (!config.projectDir.toFile().isDirectory()) {
            throw new IllegalArgumentException(
                    "projectDir does not exist or is not a directory: " + config.projectDir);
        }
        RunnerLogger logger = config.logger;
        EffectiveConfiguration effective = resolve();
        if (!(effective.mode() == ExecutionMode.IN_PROCESS || config.changeWriter == null)) {
            throw new IllegalArgumentException(
                    "Custom ChangeWriter implementations require executionMode(IN_PROCESS)");
        }
        logger.lifecycle(memoryPlan(effective));

        // Validate ownership before recipes can modify files, including during Stage 0.
        List<String> additionalSpecializedExclusions;
        if (parserRegistry.getCustomized() && !config.skipPluginRun) {
            additionalSpecializedExclusions = new ArrayList<>();
            for (List<Path> files :
                    parserRegistry
                            .collect(
                                    config.projectDir.toAbsolutePath().normalize(),
                                    effective.excludePaths(),
                                    effective.plainTextMasks(),
                                    true)
                            .values()) {
                for (Path it : files) {
                    additionalSpecializedExclusions.add(
                            ParserRegistry.literalExclusion(
                                    config.projectDir.toAbsolutePath().normalize().relativize(it)));
                }
            }
        } else {
            additionalSpecializedExclusions = List.of();
        }
        List<ExecutorAttempt> attempts = new ArrayList<>();
        if (config.skipPluginRun) {
            return runFullFallback(effective, null, attempts);
        }
        boolean anyComma = false;
        for (String exclusion : additionalSpecializedExclusions) {
            if (exclusion.indexOf(',') >= 0) {
                anyComma = true;
                break;
            }
        }
        if (anyComma) {
            logger.warn(
                    "Stage 0 cannot safely encode specialized parser exclusions containing commas; "
                            + "using the full LST fallback.");
            return runFullFallback(effective, null, attempts);
        }

        EffectiveJvmArguments pluginPolicy =
                JvmArgumentPolicy.forPlugin(
                        config.projectDir,
                        ProcessRunner.hasBuildGradle(config.projectDir),
                        effective.execution().executorJvmArgs(),
                        effective.execution().plugin().jvmArgs());
        if (pluginPolicy.warning() != null) {
            logger.warn(pluginPolicy.warning());
        }
        List<PluginProcessAttempt> pluginProcessAttempts = new ArrayList<>();
        List<String> pluginExcludePaths = new ArrayList<>(effective.excludePaths());
        pluginExcludePaths.addAll(SpecializedOwnership.STAGE0_EXCLUDE_GLOBS);
        pluginExcludePaths.addAll(additionalSpecializedExclusions);
        PluginRunResult pluginResult =
                new PluginRecipeRunner(
                                logger,
                                effective.pluginTimeout(),
                                effective.toolConfig().rewriteGradlePluginVersion(),
                                effective.toolConfig().rewriteMavenPluginVersion(),
                                pluginPolicy.args(),
                                pluginProcessAttempts::add)
                        .run(
                                config.projectDir,
                                config.activeRecipe,
                                config.recipeArtifacts,
                                config.rewriteConfig,
                                config.rewriteConfigContent,
                                config.dryRun,
                                effective.includeMavenCentral(),
                                effective.repositories(),
                                pluginExcludePaths,
                                effective.plainTextMasks());
        for (PluginProcessAttempt it : pluginProcessAttempts) {
            attempts.add(pluginAttempt(it, pluginPolicy));
        }

        return switch (pluginResult) {
            case PluginRunResult.Success success ->
                    runSpecializedOnly(effective, pluginResult, attempts);
            case PluginRunResult.NoChanges noChanges ->
                    runSpecializedOnly(effective, pluginResult, attempts);
            case PluginRunResult.Partial partial -> runFullFallback(effective, partial, attempts);
            case PluginRunResult.Failed failed -> runFullFallback(effective, null, attempts);
            case PluginRunResult.Skipped skipped -> runFullFallback(effective, null, attempts);
        };
    }

    private RunResult runFullFallback(
            EffectiveConfiguration effective,
            PluginRunResult.@Nullable Partial partial,
            List<ExecutorAttempt> attempts) {
        ResolvedExecutionRequest request =
                request(
                        effective,
                        WorkerScope.FULL_FALLBACK,
                        partial != null ? partial.diffs().keySet() : Set.of());
        PostPluginExecutionOutcome execution = executePostPlugin(effective, request);
        attempts.add(execution.attempt());
        LstExecutionOutcome outcome = execution.outcome();
        Map<Path, String> partialDiffs = partial != null ? partial.diffs() : Map.of();
        List<Path> partialChangedFiles = partial != null ? partial.changedFiles() : List.of();
        Map<Path, String> rawDiffs = new LinkedHashMap<>(partialDiffs);
        rawDiffs.putAll(effective.mode() == ExecutionMode.FORKED ? outcome.rawDiffs() : Map.of());
        @Nullable Duration estimatedTimeSaved;
        if (partial == null) {
            estimatedTimeSaved = outcome.diagnostics().estimatedTimeSaved();
        } else {
            estimatedTimeSaved =
                    orZero(partial.estimatedTimeSaved())
                            .plus(orZero(outcome.diagnostics().estimatedTimeSaved()));
        }
        return new RunResult(
                effective.mode() == ExecutionMode.IN_PROCESS ? outcome.results() : List.of(),
                distinct(partialChangedFiles, outcome.changedFiles()),
                config.projectDir,
                rawDiffs,
                outcome.diagnostics()
                        .withStageUsed(
                                partial != null
                                        ? UsedExecutionStage.PLUGIN
                                        : outcome.diagnostics().stageUsed())
                        .withEstimatedTimeSaved(estimatedTimeSaved)
                        .withExecutorAttempts(List.copyOf(attempts)));
    }

    private RunResult runSpecializedOnly(
            EffectiveConfiguration effective,
            PluginRunResult pluginResult,
            List<ExecutorAttempt> attempts) {
        if (!hasSpecializedCandidate(effective.excludePaths(), effective.plainTextMasks())) {
            return pluginOnlyResult(pluginResult, attempts);
        }
        ResolvedExecutionRequest request = request(effective, WorkerScope.SPECIALIZED_ONLY);
        PostPluginExecutionOutcome execution;
        try {
            execution = executePostPlugin(effective, request);
        } catch (ForkedWorkerException failure) {
            loggerSpecializedFailure(failure.getMessage());
            attempts.add(failure.getAttempt());
            return pluginOnlyResult(pluginResult, attempts);
        } catch (Exception failure) {
            loggerSpecializedFailure(failure.getMessage());
            attempts.add(
                    new ExecutorAttempt(
                            LogicalExecutor.LST_WORKER,
                            ExecutorPhase.SPECIALIZED_ONLY,
                            ".",
                            null,
                            effective.mode() == ExecutionMode.FORKED
                                    ? JvmArgumentPolicy.forWorker(
                                                    effective.execution().executorJvmArgs(),
                                                    effective.execution().lstWorker().jvmArgs())
                                            .source()
                                    : JvmConfigurationSource.RUNNER,
                            null,
                            null,
                            0,
                            ExecutorOutcome.FAILED,
                            null,
                            take(failure.getMessage(), 2_000)));
            return pluginOnlyResult(pluginResult, attempts);
        }
        attempts.add(execution.attempt());
        LstExecutionOutcome outcome = execution.outcome();
        Map<Path, String> pluginDiffs = pluginDiffs(pluginResult);
        List<Path> pluginChangedFiles = pluginChangedFiles(pluginResult);
        Map<Path, String> rawDiffs = new LinkedHashMap<>(pluginDiffs);
        rawDiffs.putAll(effective.mode() == ExecutionMode.FORKED ? outcome.rawDiffs() : Map.of());
        return new RunResult(
                effective.mode() == ExecutionMode.IN_PROCESS ? outcome.results() : List.of(),
                distinct(pluginChangedFiles, outcome.changedFiles()),
                config.projectDir,
                rawDiffs,
                outcome.diagnostics()
                        .withStageUsed(UsedExecutionStage.PLUGIN)
                        .withEstimatedTimeSaved(
                                orZero(pluginTimeSaved(pluginResult))
                                        .plus(orZero(outcome.diagnostics().estimatedTimeSaved())))
                        .withExecutorAttempts(List.copyOf(attempts)));
    }

    private PostPluginExecutionOutcome executePostPlugin(
            EffectiveConfiguration effective, ResolvedExecutionRequest request) {
        PostPluginExecutor executor;
        if (effective.mode() == ExecutionMode.IN_PROCESS) {
            executor = new InProcessLstExecutor(config.logger);
        } else {
            EffectiveJvmArguments policy =
                    JvmArgumentPolicy.forWorker(
                            effective.execution().executorJvmArgs(),
                            effective.execution().lstWorker().jvmArgs());
            if (policy.warning() != null) {
                config.logger.warn(policy.warning());
            }
            executor =
                    new ForkedPostPluginExecutor(
                            config.logger,
                            policy,
                            effective.workerTimeout(),
                            config.workerCommandFactory);
        }
        return executor.execute(request);
    }

    private RunResult pluginOnlyResult(
            PluginRunResult pluginResult, List<ExecutorAttempt> attempts) {
        return new RunResult(
                List.of(),
                pluginChangedFiles(pluginResult),
                config.projectDir,
                pluginDiffs(pluginResult),
                ExecutionDiagnostics.PLUGIN
                        .withEstimatedTimeSaved(pluginTimeSaved(pluginResult))
                        .withExecutorAttempts(List.copyOf(attempts)));
    }

    private ExecutorAttempt pluginAttempt(PluginProcessAttempt attempt, EffectiveJvmArguments jvm) {
        return new ExecutorAttempt(
                attempt.executor(),
                attempt.phase(),
                attempt.workingDirectory(),
                null,
                jvm.source(),
                jvm.maximumHeapBytes(),
                null,
                attempt.durationMillis(),
                attempt.outcome(),
                attempt.exitCode(),
                take(attempt.message(), 2_000));
    }

    private EffectiveConfiguration resolve() {
        Path configFile = config.configFile;
        if (configFile == null) {
            configFile = RewriteRunner.findConfigCaseInsensitive(config.projectDir);
        }
        if (configFile == null) {
            configFile =
                    RewriteRunner.findConfigCaseInsensitive(
                            Paths.get(System.getProperty("user.home"), ".rewriterunner"));
        }
        ToolConfig toolConfig = ToolConfig.load(configFile, config.logger);
        Duration processTimeout =
                DurationParser.requirePositive(
                        config.subprocessRunTimeout != null
                                ? config.subprocessRunTimeout
                                : toolConfig.subprocessRunTimeout(),
                        "processTimeout");
        Duration pluginTimeout =
                DurationParser.requirePositive(
                        config.pluginRunTimeout != null
                                ? config.pluginRunTimeout
                                : toolConfig.pluginRunTimeout(),
                        "pluginTimeout");
        Duration resolverConnectTimeout =
                DurationParser.requirePositive(
                        config.artifactResolverConnectTimeout != null
                                ? config.artifactResolverConnectTimeout
                                : toolConfig.artifactResolverConnectTimeout(),
                        "resolverConnectTimeout");
        Duration resolverRequestTimeout =
                DurationParser.requirePositive(
                        config.artifactResolverRequestTimeout != null
                                ? config.artifactResolverRequestTimeout
                                : toolConfig.artifactResolverRequestTimeout(),
                        "resolverRequestTimeout");
        ExecutionConfig configuredExecution = toolConfig.execution();
        ExecutionConfig execution =
                new ExecutionConfig(
                        config.executionMode != null
                                ? config.executionMode
                                : configuredExecution.mode(),
                        config.executorJvmArgs != null
                                ? config.executorJvmArgs
                                : configuredExecution.executorJvmArgs(),
                        configuredExecution
                                .plugin()
                                .withJvmArgs(
                                        config.pluginExecutorJvmArgs != null
                                                ? config.pluginExecutorJvmArgs
                                                : configuredExecution.plugin().jvmArgs()),
                        configuredExecution
                                .lstWorker()
                                .withJvmArgs(
                                        config.lstWorkerJvmArgs != null
                                                ? config.lstWorkerJvmArgs
                                                : configuredExecution.lstWorker().jvmArgs())
                                .withTimeout(
                                        config.lstWorkerTimeout != null
                                                ? config.lstWorkerTimeout
                                                : configuredExecution.lstWorker().timeout()));
        Duration lstWorkerTimeout = execution.lstWorker().timeout();
        if (lstWorkerTimeout != null) {
            DurationParser.requirePositive(lstWorkerTimeout, "lstWorkerTimeout");
        }
        // NOTE(java-port): locals keep the Kotlin named-argument evaluation order, so the
        // env-var warnings of resolvedCacheDir()/resolvedArtifactRepositories() log in the same
        // order; resolvedCacheDir() still runs only when no cacheDir override was given.
        ToolConfig effectiveToolConfig =
                toolConfig
                        .withSubprocessRunTimeout(processTimeout)
                        .withPluginRunTimeout(pluginTimeout)
                        .withArtifactResolverConnectTimeout(resolverConnectTimeout)
                        .withArtifactResolverRequestTimeout(resolverRequestTimeout);
        Path cacheDir =
                (config.cacheDir != null ? config.cacheDir : toolConfig.resolvedCacheDir())
                        .toAbsolutePath()
                        .normalize();
        List<String> excludePaths =
                config.excludePaths.isEmpty()
                        ? toolConfig.parse().excludePaths()
                        : config.excludePaths;
        List<String> plainTextMasks = toolConfig.resolvedPlainTextMasks(config.plainTextMasks);
        List<RepositoryConfig> repositories =
                new ArrayList<>(toolConfig.resolvedArtifactRepositories());
        repositories.addAll(config.artifactRepositories);
        return new EffectiveConfiguration(
                execution.mode(),
                execution,
                effectiveToolConfig,
                cacheDir,
                excludePaths,
                plainTextMasks,
                repositories,
                config.includeMavenCentral != null
                        ? config.includeMavenCentral
                        : toolConfig.includeMavenCentral(),
                config.artifactDownloadThreads != null
                        ? config.artifactDownloadThreads
                        : toolConfig.artifactDownloadThreads(),
                pluginTimeout,
                resolverConnectTimeout,
                resolverRequestTimeout,
                execution.lstWorker().timeout());
    }

    // NOTE(java-port): the Kotlin extension `EffectiveConfiguration.request(scope, protectedPaths =
    // emptySet())`.
    private ResolvedExecutionRequest request(EffectiveConfiguration effective, WorkerScope scope) {
        return request(effective, scope, Set.of());
    }

    private ResolvedExecutionRequest request(
            EffectiveConfiguration effective, WorkerScope scope, Set<Path> protectedPaths) {
        Set<String> protectedPathStrings = new LinkedHashSet<>();
        for (Path it : protectedPaths) {
            protectedPathStrings.add(it.toString().replace('\\', '/'));
        }
        return new ResolvedExecutionRequest(
                UUID.randomUUID().toString(),
                scope,
                config.projectDir.toAbsolutePath().normalize(),
                config.activeRecipe,
                config.recipeArtifacts,
                config.rewriteConfig != null
                        ? config.rewriteConfig.toAbsolutePath().normalize()
                        : null,
                config.rewriteConfigContent,
                config.dryRun,
                effective.excludePaths(),
                effective.plainTextMasks(),
                protectedPathStrings,
                effective.toolConfig(),
                effective.cacheDir(),
                effective.repositories(),
                effective.includeMavenCentral(),
                effective.downloadThreads(),
                effective.resolverConnectTimeout(),
                effective.resolverRequestTimeout(),
                config.changeWriter,
                parserRegistry.getRegistrations());
    }

    private String memoryPlan(EffectiveConfiguration effective) {
        EffectiveJvmArguments plugin =
                JvmArgumentPolicy.forPlugin(
                        config.projectDir,
                        ProcessRunner.hasBuildGradle(config.projectDir),
                        effective.execution().executorJvmArgs(),
                        effective.execution().plugin().jvmArgs());
        EffectiveJvmArguments worker =
                JvmArgumentPolicy.forWorker(
                        effective.execution().executorJvmArgs(),
                        effective.execution().lstWorker().jvmArgs());
        StringBuilder builder = new StringBuilder();
        builder.append("Memory plan: Coordinator: caller-managed; ");
        builder.append("plugin: " + describeHeap(plugin) + "; ");
        builder.append("LST worker: " + describeHeap(worker) + "; ");
        builder.append("heavy execution: sequential");
        return builder.toString();
    }

    private String describeHeap(EffectiveJvmArguments jvm) {
        Long maximumHeapBytes = jvm.maximumHeapBytes();
        if (maximumHeapBytes != null) {
            return AutomaticHeapSizer.formatBytes(maximumHeapBytes)
                    + " ("
                    + jvm.source().name().toLowerCase(Locale.ROOT)
                    + ")";
        }
        return jvm.source().name().toLowerCase(Locale.ROOT);
    }

    private void loggerSpecializedFailure(@Nullable String message) {
        config.logger.warn(
                "Specialized parser pass failed after a successful plugin run; "
                        + "preserving plugin results. Cause: "
                        + (message != null ? message : "unknown failure"));
    }

    /**
     * Avoid starting a worker after a plugin-only run when no owned file can possibly be in scope.
     * The preflight is deliberately bounded and conservative: an excluded or conventional output
     * directory is pruned, while reaching the depth limit returns true so an uncertain scan never
     * suppresses a potentially required specialized pass.
     */
    private boolean hasSpecializedCandidate(
            List<String> excludePaths, List<String> plainTextMasks) {
        try {
            Path projectDir = config.projectDir.toAbsolutePath().normalize();
            if (parserRegistry.getCustomized()) {
                return !parserRegistry
                        .collect(projectDir, excludePaths, plainTextMasks, true)
                        .isEmpty();
            }
            List<PathMatcher> excludeMatchers = new ArrayList<>(excludePaths.size());
            for (String it : excludePaths) {
                excludeMatchers.add(FileSystems.getDefault().getPathMatcher("glob:" + it));
            }
            // NOTE(java-port): one-element arrays stand in for the Kotlin `var`s captured by the
            // anonymous visitor.
            boolean[] found = {false};
            boolean[] depthLimitReached = {false};
            Files.walkFileTree(
                    projectDir,
                    Set.of(),
                    SPECIALIZED_CANDIDATE_WALK_MAX_DEPTH,
                    new SimpleFileVisitor<Path>() {
                        @Override
                        public FileVisitResult preVisitDirectory(
                                Path directory, BasicFileAttributes attrs) {
                            if (directory.equals(projectDir)) {
                                return FileVisitResult.CONTINUE;
                            }
                            Path relative = projectDir.relativize(directory);
                            boolean excludedDir = false;
                            for (Path it : relative) {
                                if (FileCollector.DEFAULT_EXCLUDED_DIRS.contains(it.toString())) {
                                    excludedDir = true;
                                    break;
                                }
                            }
                            if (excludedDir || matchesExcluded(relative, excludeMatchers)) {
                                return FileVisitResult.SKIP_SUBTREE;
                            }
                            if (relative.getNameCount() >= SPECIALIZED_CANDIDATE_WALK_MAX_DEPTH) {
                                depthLimitReached[0] = true;
                            }
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                            Path relative = projectDir.relativize(file);
                            if (!attrs.isRegularFile()
                                    || matchesExcluded(relative, excludeMatchers)) {
                                return FileVisitResult.CONTINUE;
                            }
                            String name = file.getFileName().toString();
                            boolean ownedExtension = false;
                            for (String extension : SpecializedOwnership.EXTENSIONS) {
                                if (name.endsWith(extension)) {
                                    ownedExtension = true;
                                    break;
                                }
                            }
                            if (name.startsWith("Dockerfile")
                                    || name.startsWith("Containerfile")
                                    || ownedExtension) {
                                found[0] = true;
                                return FileVisitResult.TERMINATE;
                            }
                            return FileVisitResult.CONTINUE;
                        }
                    });
            return found[0] || depthLimitReached[0];
        } catch (Exception e) {
            // A failed preflight must not suppress the owned-set execution path.
            return true;
        }
    }

    private record EffectiveConfiguration(
            ExecutionMode mode,
            ExecutionConfig execution,
            ToolConfig toolConfig,
            Path cacheDir,
            List<String> excludePaths,
            List<String> plainTextMasks,
            List<RepositoryConfig> repositories,
            boolean includeMavenCentral,
            int downloadThreads,
            Duration pluginTimeout,
            Duration resolverConnectTimeout,
            Duration resolverRequestTimeout,
            @Nullable Duration workerTimeout) {}

    private static boolean matchesExcluded(Path relative, List<PathMatcher> matchers) {
        for (PathMatcher it : matchers) {
            if (it.matches(relative)) {
                return true;
            }
        }
        return false;
    }

    private static Map<Path, String> pluginDiffs(PluginRunResult result) {
        return switch (result) {
            case PluginRunResult.Success success -> success.diffs();
            case PluginRunResult.Partial partial -> partial.diffs();
            default -> Map.of();
        };
    }

    private static List<Path> pluginChangedFiles(PluginRunResult result) {
        return switch (result) {
            case PluginRunResult.Success success -> success.changedFiles();
            case PluginRunResult.Partial partial -> partial.changedFiles();
            default -> List.of();
        };
    }

    private static @Nullable Duration pluginTimeSaved(PluginRunResult result) {
        return switch (result) {
            case PluginRunResult.Success success -> success.estimatedTimeSaved();
            case PluginRunResult.Partial partial -> partial.estimatedTimeSaved();
            case PluginRunResult.NoChanges noChanges -> Duration.ZERO;
            default -> null;
        };
    }

    // NOTE(java-port): Kotlin's `x ?: Duration.ZERO`.
    private static Duration orZero(@Nullable Duration duration) {
        return duration != null ? duration : Duration.ZERO;
    }

    // NOTE(java-port): Kotlin's `(first + second).distinct()`.
    private static List<Path> distinct(List<Path> first, List<Path> second) {
        LinkedHashSet<Path> merged = new LinkedHashSet<>(first);
        merged.addAll(second);
        return new ArrayList<>(merged);
    }

    // NOTE(java-port): Kotlin's `message?.take(n)`.
    private static @Nullable String take(@Nullable String message, int n) {
        if (message == null) {
            return null;
        }
        return message.length() > n ? message.substring(0, n) : message;
    }
}
