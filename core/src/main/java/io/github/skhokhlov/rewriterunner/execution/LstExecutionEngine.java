package io.github.skhokhlov.rewriterunner.execution;

import io.github.skhokhlov.rewriterunner.AetherContext;
import io.github.skhokhlov.rewriterunner.ExecutionDiagnostics;
import io.github.skhokhlov.rewriterunner.NoOpRunnerLogger;
import io.github.skhokhlov.rewriterunner.RunnerLogger;
import io.github.skhokhlov.rewriterunner.UsedExecutionStage;
import io.github.skhokhlov.rewriterunner.apply.AppliedChange;
import io.github.skhokhlov.rewriterunner.apply.ChangeKind;
import io.github.skhokhlov.rewriterunner.apply.ChangeWriter;
import io.github.skhokhlov.rewriterunner.apply.DiskChangeWriter;
import io.github.skhokhlov.rewriterunner.apply.WriteOutcome;
import io.github.skhokhlov.rewriterunner.lst.LstBuildResult;
import io.github.skhokhlov.rewriterunner.lst.LstBuilder;
import io.github.skhokhlov.rewriterunner.recipe.RecipeArtifactResolver;
import io.github.skhokhlov.rewriterunner.recipe.RecipeLoader;
import io.github.skhokhlov.rewriterunner.recipe.RecipeRunner;

import org.jspecify.annotations.Nullable;
import org.openrewrite.Recipe;
import org.openrewrite.Result;
import org.openrewrite.SourceFile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared LST implementation. The coordinator never invokes this in default mode; it is executed
 * either directly for explicit in-process compatibility or by WorkerMain in a separate JVM.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public final class LstExecutionEngine {
    private final RunnerLogger logger;

    public LstExecutionEngine() {
        this(NoOpRunnerLogger.INSTANCE);
    }

    public LstExecutionEngine(RunnerLogger logger) {
        this.logger = logger;
    }

    public LstExecutionOutcome execute(ResolvedExecutionRequest request) {
        return switch (request.scope()) {
            case FULL_FALLBACK -> executeFullFallback(request);
            case SPECIALIZED_ONLY -> executeSpecializedOnly(request);
        };
    }

    private LstExecutionOutcome executeFullFallback(ResolvedExecutionRequest request) {
        logger.lifecycle("[1/7] Loading configuration");
        logger.info("      Cache dir: " + request.cacheDir());
        AetherContext recipeAetherContext =
                AetherContext.build(
                        request.cacheDir().resolve("repository"),
                        request.repositories(),
                        request.resolverConnectTimeout(),
                        request.resolverRequestTimeout(),
                        request.downloadThreads(),
                        List.of("test", "provided", "system"),
                        request.includeMavenCentral(),
                        logger);
        AetherContext projectAetherContext = projectAetherContext(request);
        List<Path> recipeJars = resolveRecipeJars(request, recipeAetherContext);

        try (RecipeLoader recipeLoader = new RecipeLoader(logger)) {
            Recipe recipe = loadRecipe(recipeLoader, request, recipeJars);
            logger.info("      Recipe ready: " + recipe.getName());
            logger.lifecycle("[4/7] Building LST for " + request.projectDir());
            LstBuildResult lstBuildResult =
                    new LstBuilder(
                                    logger,
                                    request.cacheDir(),
                                    request.toolConfig(),
                                    projectAetherContext)
                            .withParserRegistrations(request.parserRegistrations())
                            .build(
                                    request.projectDir(),
                                    request.excludePaths(),
                                    request.plainTextMasks());
            List<SourceFile> sourceFiles = lstBuildResult.sourceFiles();
            logger.lifecycle("      LST built: " + sourceFiles.size() + " file(s)");
            logger.lifecycle(
                    "[5/7] Running recipe '"
                            + recipe.getName()
                            + "' against "
                            + sourceFiles.size()
                            + " file(s)");
            List<Result> results = new RecipeRunner(logger).run(recipe, sourceFiles);
            List<Result> effectiveResults = new ArrayList<>();
            for (Result result : results) {
                // NOTE(java-port): Kotlin's `null in set` is false; Java's immutable sets throw on
                // contains(null), so the null path is checked first.
                @Nullable String path = normalizedPath(result);
                if (!(path != null && request.protectedPaths().contains(path))) {
                    effectiveResults.add(result);
                }
            }
            WriteOutcome writeOutcome = applyResults(request, effectiveResults);
            ExecutionDiagnostics diagnostics =
                    lstBuildResult
                            .executionDiagnostics()
                            .withEstimatedTimeSaved(timeSavings(effectiveResults))
                            .withWriteOutcome(writeOutcome);
            return new LstExecutionOutcome(
                    effectiveResults,
                    rawDiffs(effectiveResults),
                    changedFiles(request.projectDir(), writeOutcome),
                    diagnostics);
        }
    }

    private LstExecutionOutcome executeSpecializedOnly(ResolvedExecutionRequest request) {
        logger.lifecycle("[0/7] Running specialized parser pass");
        LstBuildResult lstBuildResult =
                new LstBuilder(
                                logger,
                                request.cacheDir(),
                                request.toolConfig(),
                                projectAetherContext(request))
                        .withParserRegistrations(request.parserRegistrations(), true)
                        .build(
                                request.projectDir(),
                                request.excludePaths(),
                                request.plainTextMasks());
        if (lstBuildResult.sourceFiles().isEmpty()) {
            return new LstExecutionOutcome(
                    Collections.emptyList(),
                    Collections.emptyMap(),
                    Collections.emptyList(),
                    lstBuildResult.executionDiagnostics());
        }

        AetherContext recipeAetherContext =
                AetherContext.build(
                        request.cacheDir().resolve("repository"),
                        request.repositories(),
                        request.resolverConnectTimeout(),
                        request.resolverRequestTimeout(),
                        request.downloadThreads(),
                        List.of(),
                        request.includeMavenCentral(),
                        logger);
        List<Path> recipeJars = resolveRecipeJars(request, recipeAetherContext);
        try (RecipeLoader recipeLoader = new RecipeLoader(logger)) {
            Recipe recipe = loadRecipe(recipeLoader, request, recipeJars);
            List<Result> results =
                    new RecipeRunner(logger).run(recipe, lstBuildResult.sourceFiles());
            WriteOutcome writeOutcome = applyResults(request, results);
            return new LstExecutionOutcome(
                    results,
                    rawDiffs(results),
                    changedFiles(request.projectDir(), writeOutcome),
                    lstBuildResult
                            .executionDiagnostics()
                            .withStageUsed(UsedExecutionStage.PLUGIN)
                            .withEstimatedTimeSaved(timeSavings(results))
                            .withWriteOutcome(writeOutcome));
        }
    }

    // NOTE(java-port): Kotlin's results.fold(Duration.ZERO) { total, result -> total.plus(...) }.
    private static Duration timeSavings(List<Result> results) {
        Duration total = Duration.ZERO;
        for (Result result : results) {
            total = total.plus(result.getTimeSavings());
        }
        return total;
    }

    private AetherContext projectAetherContext(ResolvedExecutionRequest request) {
        return AetherContext.build(
                Paths.get(System.getProperty("user.home"), ".m2", "repository"),
                request.repositories(),
                request.resolverConnectTimeout(),
                request.resolverRequestTimeout(),
                request.downloadThreads(),
                List.of(),
                request.includeMavenCentral(),
                logger);
    }

    private List<Path> resolveRecipeJars(
            ResolvedExecutionRequest request, AetherContext recipeAetherContext) {
        if (request.recipeArtifacts().isEmpty()) {
            logger.lifecycle("[2/7] No recipe artifacts specified — using classpath recipes only");
            return List.of();
        } else {
            logger.lifecycle(
                    "[2/7] Resolving " + request.recipeArtifacts().size() + " recipe artifact(s)");
            return new RecipeArtifactResolver(recipeAetherContext, logger)
                    .resolveAll(request.recipeArtifacts());
        }
    }

    private Recipe loadRecipe(
            RecipeLoader recipeLoader, ResolvedExecutionRequest request, List<Path> recipeJars) {
        @Nullable String rewriteConfigContent = request.rewriteConfigContent();
        if (rewriteConfigContent != null) {
            return recipeLoader.load(recipeJars, request.activeRecipe(), rewriteConfigContent);
        } else {
            @Nullable Path rewriteConfig = request.rewriteConfig();
            if (rewriteConfig == null) {
                Path yaml = request.projectDir().resolve("rewrite.yaml");
                rewriteConfig =
                        Files.exists(yaml) ? yaml : request.projectDir().resolve("rewrite.yml");
            }
            return recipeLoader.load(recipeJars, request.activeRecipe(), rewriteConfig);
        }
    }

    private WriteOutcome applyResults(ResolvedExecutionRequest request, List<Result> results) {
        if (request.dryRun()) {
            logger.lifecycle(
                    "[6/7] Dry-run mode: skipping disk writes ("
                            + results.size()
                            + " file(s) would change)");
            return WriteOutcome.EMPTY;
        }
        @Nullable ChangeWriter changeWriter = request.changeWriter();
        return (changeWriter != null
                        ? changeWriter
                        : new DiskChangeWriter(request.projectDir(), logger))
                .apply(results);
    }

    private Map<Path, String> rawDiffs(List<Result> results) {
        Map<Path, String> diffs = new LinkedHashMap<>();
        for (Result result : results) {
            @Nullable SourceFile source =
                    result.getAfter() != null ? result.getAfter() : result.getBefore();
            @Nullable Path path = source != null ? source.getSourcePath() : null;
            if (path == null) {
                continue;
            }
            diffs.put(path, result.diff());
        }
        return diffs;
    }

    private List<Path> changedFiles(Path projectDir, WriteOutcome outcome) {
        List<Path> changed = new ArrayList<>();
        for (AppliedChange it : outcome.successes()) {
            if (it.kind() != ChangeKind.DELETED) {
                changed.add(projectDir.resolve(it.path()));
            }
        }
        return changed;
    }

    private @Nullable String normalizedPath(Result result) {
        @Nullable SourceFile source =
                result.getAfter() != null ? result.getAfter() : result.getBefore();
        if (source == null) {
            return null;
        }
        @Nullable Path sourcePath = source.getSourcePath();
        return sourcePath != null ? sourcePath.toString().replace('\\', '/') : null;
    }
}
