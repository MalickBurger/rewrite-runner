package io.github.skhokhlov.rewriterunner.plugin;

import io.github.skhokhlov.rewriterunner.NoOpRunnerLogger;
import io.github.skhokhlov.rewriterunner.RunnerLogger;
import io.github.skhokhlov.rewriterunner.config.RepositoryConfig;
import io.github.skhokhlov.rewriterunner.config.ToolConfigDefaults;
import io.github.skhokhlov.rewriterunner.lst.utils.BuildUnit;
import io.github.skhokhlov.rewriterunner.lst.utils.BuildUnitDiscoveryResult;
import io.github.skhokhlov.rewriterunner.lst.utils.ProcessRunner;

import org.jspecify.annotations.Nullable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

/** Internal API: not part of the supported library surface. */
public final class PluginRecipeRunner {
    private final RunnerLogger logger;
    private final PluginBuildStrategy gradleStrategy;
    private final PluginBuildStrategy mavenStrategy;

    /** The Kotlin defaults for every argument except the two strategies. */
    public PluginRecipeRunner(
            PluginBuildStrategy gradleStrategy, PluginBuildStrategy mavenStrategy) {
        this(
                NoOpRunnerLogger.INSTANCE,
                ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                ToolConfigDefaults.REWRITE_GRADLE_PLUGIN_VERSION,
                ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION,
                List.of(),
                attempt -> {},
                gradleStrategy,
                mavenStrategy);
    }

    /**
     * The default {@link GradlePluginStrategy} and {@link MavenPluginStrategy}, built from the
     * arguments.
     */
    public PluginRecipeRunner(
            RunnerLogger logger,
            Duration timeout,
            String rewriteGradlePluginVersion,
            String rewriteMavenPluginVersion,
            List<String> pluginJvmArgs,
            Consumer<PluginProcessAttempt> attemptCollector) {
        this(
                logger,
                timeout,
                rewriteGradlePluginVersion,
                rewriteMavenPluginVersion,
                pluginJvmArgs,
                attemptCollector,
                new GradlePluginStrategy(
                        logger,
                        timeout,
                        rewriteGradlePluginVersion,
                        pluginJvmArgs,
                        attemptCollector),
                new MavenPluginStrategy(
                        logger,
                        timeout,
                        rewriteMavenPluginVersion,
                        pluginJvmArgs,
                        attemptCollector));
    }

    // NOTE(java-port): the canonical constructor keeps every Kotlin constructor parameter;
    // timeout, the plugin versions, pluginJvmArgs and attemptCollector only fed the default
    // strategies, so they are not read when the strategies are supplied.
    public PluginRecipeRunner(
            RunnerLogger logger,
            Duration timeout,
            String rewriteGradlePluginVersion,
            String rewriteMavenPluginVersion,
            List<String> pluginJvmArgs,
            Consumer<PluginProcessAttempt> attemptCollector,
            PluginBuildStrategy gradleStrategy,
            PluginBuildStrategy mavenStrategy) {
        this.logger = logger;
        this.gradleStrategy = gradleStrategy;
        this.mavenStrategy = mavenStrategy;
    }

    /**
     * {@link #run(Path, String, List, Path, String, boolean, boolean, List, List, List)} with no
     * exclusions or plain-text masks.
     */
    public PluginRunResult run(
            Path projectDir,
            String activeRecipe,
            List<String> recipeArtifacts,
            @Nullable Path rewriteConfig,
            @Nullable String rewriteConfigContent,
            boolean dryRun,
            boolean includeMavenCentral,
            List<RepositoryConfig> artifactRepositories) {
        return run(
                projectDir,
                activeRecipe,
                recipeArtifacts,
                rewriteConfig,
                rewriteConfigContent,
                dryRun,
                includeMavenCentral,
                artifactRepositories,
                List.of(),
                List.of());
    }

    /**
     * {@link #run(Path, String, List, Path, String, boolean, boolean, List, List, List)} with no
     * plain-text masks.
     */
    public PluginRunResult run(
            Path projectDir,
            String activeRecipe,
            List<String> recipeArtifacts,
            @Nullable Path rewriteConfig,
            @Nullable String rewriteConfigContent,
            boolean dryRun,
            boolean includeMavenCentral,
            List<RepositoryConfig> artifactRepositories,
            List<String> excludePaths) {
        return run(
                projectDir,
                activeRecipe,
                recipeArtifacts,
                rewriteConfig,
                rewriteConfigContent,
                dryRun,
                includeMavenCentral,
                artifactRepositories,
                excludePaths,
                List.of());
    }

    /**
     * Runs the official OpenRewrite plugin for {@code projectDir}.
     *
     * <p>When {@code projectDir} itself has a build descriptor, the plugin runs there exactly as
     * before (Gradle before Maven when both are present). When the root has <b>no</b> descriptor,
     * this discovers orphan build units in subdirectories (root-less monorepo) and runs the plugin
     * in each, rebasing every diff to {@code projectDir}. The aggregate is:
     *
     * <ul>
     *   <li>{@link PluginRunResult.Success} / {@link PluginRunResult.NoChanges} when every
     *       discovered unit was covered without failure,
     *   <li>{@link PluginRunResult.Partial} when some units produced diffs but others failed or
     *       discovery was truncated — the caller keeps the diffs and falls back to the LST pipeline
     *       for the remainder,
     *   <li>{@link PluginRunResult.Failed} / {@link PluginRunResult.Skipped} when nothing usable
     *       was produced.
     * </ul>
     *
     * @param excludePaths Glob patterns of files to exclude from parsing. Passed verbatim to
     *     whichever strategy ({@code gradleStrategy} / {@code mavenStrategy}) is dispatched; each
     *     strategy renders them in its own native plugin format.
     * @param plainTextMasks Glob patterns of otherwise-unhandled files to parse as plain text.
     *     Passed verbatim to the selected strategy so Stage 0 and the LST fallback see the same
     *     resolved list.
     */
    public PluginRunResult run(
            Path projectDir,
            String activeRecipe,
            List<String> recipeArtifacts,
            @Nullable Path rewriteConfig,
            @Nullable String rewriteConfigContent,
            boolean dryRun,
            boolean includeMavenCentral,
            List<RepositoryConfig> artifactRepositories,
            List<String> excludePaths,
            List<String> plainTextMasks) {
        Function<Path, PluginRunResult> runUnit =
                unitDir ->
                        runForDir(
                                unitDir,
                                projectDir,
                                activeRecipe,
                                recipeArtifacts,
                                rewriteConfig,
                                rewriteConfigContent,
                                dryRun,
                                includeMavenCentral,
                                artifactRepositories,
                                excludePaths,
                                plainTextMasks);

        if (ProcessRunner.hasBuildGradle(projectDir)
                || Files.exists(projectDir.resolve("pom.xml"))) {
            return runUnit.apply(projectDir);
        }

        // Root-less monorepo: discover orphan build units in subdirectories.
        BuildUnitDiscoveryResult discovery =
                ProcessRunner.discoverBuildUnitResult(projectDir, logger);
        LinkedHashSet<Path> distinctDirs = new LinkedHashSet<>();
        for (BuildUnit unit : discovery.units()) {
            distinctDirs.add(unit.dir());
        }
        List<Path> unitDirs = new ArrayList<>(distinctDirs);
        if (unitDirs.isEmpty()) {
            return new PluginRunResult.Skipped("no Gradle or Maven build tool found");
        }

        // The plugin runs from each unit dir, not the repository root, so root-relative inputs
        // must be rebased to keep Stage 0 equivalent to the LST fallback (which runs from root):
        //  - an implicit root rewrite.yaml is invisible from a subdir, so resolve it explicitly
        //    (its absolute path is forwarded to the plugin regardless of the run dir);
        //  - exclude / plain-text globs anchored to a unit's own path must drop that prefix.
        Path effectiveRewriteConfig;
        if (rewriteConfig == null && rewriteConfigContent == null) {
            Path yaml = projectDir.resolve("rewrite.yaml");
            if (Files.exists(yaml)) {
                effectiveRewriteConfig = yaml;
            } else {
                Path yml = projectDir.resolve("rewrite.yml");
                effectiveRewriteConfig = Files.exists(yml) ? yml : null;
            }
        } else {
            effectiveRewriteConfig = rewriteConfig;
        }

        logger.info(
                "      Root has no build file; running plugin in "
                        + unitDirs.size()
                        + " orphan unit(s)");
        List<UnitResult> perUnit = new ArrayList<>(unitDirs.size());
        for (Path unitDir : unitDirs) {
            perUnit.add(
                    new UnitResult(
                            unitDir,
                            runForDir(
                                    unitDir,
                                    projectDir,
                                    activeRecipe,
                                    recipeArtifacts,
                                    effectiveRewriteConfig,
                                    rewriteConfigContent,
                                    dryRun,
                                    includeMavenCentral,
                                    artifactRepositories,
                                    rebaseGlobsForUnit(excludePaths, projectDir, unitDir),
                                    rebaseGlobsForUnit(plainTextMasks, projectDir, unitDir))));
        }
        return aggregate(perUnit, discovery.truncated());
    }

    /**
     * Rebases project-root-relative glob patterns so they apply when the plugin runs from {@code
     * unitDir} instead of {@code rootDir}. A pattern anchored to the unit's own path (e.g. {@code
     * svc-a/generated/**} for unit {@code svc-a}) loses that prefix; globs that match anywhere
     * ({@code **}{@code /...}) or that target other units are left unchanged (the latter simply
     * match nothing inside this unit).
     */
    private static List<String> rebaseGlobsForUnit(
            List<String> patterns, Path rootDir, Path unitDir) {
        if (patterns.isEmpty() || rootDir.equals(unitDir)) {
            return patterns;
        }
        String prefix = rootDir.relativize(unitDir).toString().replace('\\', '/');
        if (prefix.isEmpty()) {
            return patterns;
        }
        String anchored = prefix + "/";
        List<String> rebased = new ArrayList<>(patterns.size());
        for (String pattern : patterns) {
            rebased.add(
                    pattern.startsWith(anchored) ? pattern.substring(anchored.length()) : pattern);
        }
        return rebased;
    }

    /** Runs Gradle-then-Maven for a single directory, rebasing diffs to {@code rootDir}. */
    private PluginRunResult runForDir(
            Path unitDir,
            Path rootDir,
            String activeRecipe,
            List<String> recipeArtifacts,
            @Nullable Path rewriteConfig,
            @Nullable String rewriteConfigContent,
            boolean dryRun,
            boolean includeMavenCentral,
            List<RepositoryConfig> artifactRepositories,
            List<String> excludePaths,
            List<String> plainTextMasks) {
        boolean hasGradle = ProcessRunner.hasBuildGradle(unitDir);
        boolean hasPom = Files.exists(unitDir.resolve("pom.xml"));

        if (!hasGradle && !hasPom) {
            return new PluginRunResult.Skipped("no Gradle or Maven build tool found");
        }

        List<PluginRunResult.Failed> failures = new ArrayList<>();

        if (hasGradle) {
            logger.info("      Trying Gradle OpenRewrite plugin");
            PluginRunResult result =
                    gradleStrategy.run(
                            unitDir,
                            rootDir,
                            activeRecipe,
                            recipeArtifacts,
                            rewriteConfig,
                            rewriteConfigContent,
                            dryRun,
                            includeMavenCentral,
                            artifactRepositories,
                            excludePaths,
                            plainTextMasks);
            switch (result) {
                case PluginRunResult.Failed failed -> failures.add(failed);
                default -> {
                    return result;
                }
            }
        }

        if (hasPom) {
            logger.info("      Trying Maven OpenRewrite plugin");
            PluginRunResult result =
                    mavenStrategy.run(
                            unitDir,
                            rootDir,
                            activeRecipe,
                            recipeArtifacts,
                            rewriteConfig,
                            rewriteConfigContent,
                            dryRun,
                            includeMavenCentral,
                            artifactRepositories,
                            excludePaths,
                            plainTextMasks);
            switch (result) {
                case PluginRunResult.Failed failed -> failures.add(failed);
                default -> {
                    return result;
                }
            }
        }

        if (!failures.isEmpty()) {
            List<String> reasons = new ArrayList<>(failures.size());
            for (PluginRunResult.Failed failure : failures) {
                reasons.add(failure.reason());
            }
            return new PluginRunResult.Failed(String.join(" ; ", reasons));
        }
        return new PluginRunResult.Skipped("no supported build tool found");
    }

    /** Folds per-unit results into one {@link PluginRunResult} for the root-less monorepo case. */
    private static PluginRunResult aggregate(List<UnitResult> perUnit, boolean truncated) {
        Map<Path, String> diffs = new LinkedHashMap<>();
        List<Path> changedFiles = new ArrayList<>();
        Duration estimatedTimeSaved = null;
        List<String> failures = new ArrayList<>();

        for (UnitResult unit : perUnit) {
            Path dir = unit.dir();
            switch (unit.result()) {
                case PluginRunResult.Success result -> {
                    diffs.putAll(result.diffs());
                    changedFiles.addAll(result.changedFiles());
                    Duration saved = result.estimatedTimeSaved();
                    if (saved != null) {
                        estimatedTimeSaved =
                                (estimatedTimeSaved != null ? estimatedTimeSaved : Duration.ZERO)
                                        .plus(saved);
                    }
                }

                case PluginRunResult.NoChanges result -> {}

                case PluginRunResult.Failed result -> failures.add(dir + ": " + result.reason());

                case PluginRunResult.Skipped result -> failures.add(dir + ": " + result.reason());

                case PluginRunResult.Partial result ->
                        failures.add(dir + ": " + String.join("; ", result.failures()));
            }
        }

        if (truncated) {
            failures.add("build-unit discovery was truncated; some subprojects were not run");
        }

        boolean fullyCovered = failures.isEmpty();
        if (!diffs.isEmpty() && fullyCovered) {
            return new PluginRunResult.Success(changedFiles, diffs, estimatedTimeSaved);
        } else if (diffs.isEmpty() && fullyCovered) {
            return PluginRunResult.NoChanges.INSTANCE;
        } else if (!diffs.isEmpty()) {
            return new PluginRunResult.Partial(changedFiles, diffs, estimatedTimeSaved, failures);
        } else if (!failures.isEmpty()) {
            return new PluginRunResult.Failed(String.join(" ; ", failures));
        } else {
            return new PluginRunResult.Skipped("no supported build tool found");
        }
    }

    private record UnitResult(Path dir, PluginRunResult result) {}
}
