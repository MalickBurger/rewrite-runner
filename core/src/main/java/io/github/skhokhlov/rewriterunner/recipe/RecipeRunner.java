package io.github.skhokhlov.rewriterunner.recipe;

import io.github.skhokhlov.rewriterunner.RunnerLogger;

import org.openrewrite.ExecutionContext;
import org.openrewrite.InMemoryExecutionContext;
import org.openrewrite.LargeSourceSet;
import org.openrewrite.Recipe;
import org.openrewrite.RecipeRun;
import org.openrewrite.Result;
import org.openrewrite.SourceFile;
import org.openrewrite.internal.InMemoryLargeSourceSet;

import java.util.List;

/**
 * Executes an OpenRewrite {@link org.openrewrite.Recipe} against a list of parsed source files and
 * returns the {@link org.openrewrite.Result} changeset.
 *
 * <p>Uses {@link org.openrewrite.internal.InMemoryLargeSourceSet} to hold all source files in
 * memory simultaneously, which is required for cross-file analysis (e.g., renaming a type used
 * across multiple files). For large projects, increase the JVM heap with {@code -Xmx}.
 */
public class RecipeRunner {
    private final RunnerLogger logger;

    public RecipeRunner(RunnerLogger logger) {
        this.logger = logger;
    }

    public RunnerLogger getLogger() {
        return logger;
    }

    /**
     * Run {@code recipe} against {@code sourceFiles} and return all {@link
     * org.openrewrite.Result}s, using the default execution context (an {@link
     * org.openrewrite.InMemoryExecutionContext} that logs warnings).
     */
    public final List<Result> run(Recipe recipe, List<SourceFile> sourceFiles) {
        return run(recipe, sourceFiles, defaultContext());
    }

    /**
     * Run {@code recipe} against {@code sourceFiles} and return all {@link
     * org.openrewrite.Result}s.
     *
     * @param recipe The activated recipe to execute.
     * @param sourceFiles The full LST (Lossless Semantic Tree) for the project, as produced by
     *     {@link io.github.skhokhlov.rewriterunner.lst.LstBuilder}.
     * @param ctx Execution context for collecting parse/recipe errors. Defaults to an {@link
     *     org.openrewrite.InMemoryExecutionContext} that logs warnings.
     * @return All results that represent a change (before != after). An empty list means the recipe
     *     made no modifications to any file.
     */
    public final List<Result> run(
            Recipe recipe, List<SourceFile> sourceFiles, ExecutionContext ctx) {
        logger.info(
                "Running recipe '"
                        + recipe.getName()
                        + "' against "
                        + sourceFiles.size()
                        + " source files");

        LargeSourceSet largeSourceSet = new InMemoryLargeSourceSet(sourceFiles);
        RecipeRun recipeRun;
        try {
            recipeRun = executeRecipe(recipe, largeSourceSet, ctx);
        } catch (LinkageError e) {
            throw new IllegalStateException(
                    "Failed to load recipe class — a required dependency may not have been"
                        + " downloaded. Try re-running with --debug to see which artifacts failed"
                        + " to resolve.",
                    e);
        }
        List<Result> results = recipeRun.getChangeset().getAllResults();

        logger.info("Recipe produced " + results.size() + " result(s)");
        return results;
    }

    /**
     * Calls {@code recipe}.run against {@code sourceSet}. Extracted as a protected open method so
     * that tests can subclass {@link RecipeRunner} and simulate failure scenarios (e.g. {@link
     * LinkageError} caused by a missing transitive dependency JAR) without needing a real broken
     * classpath.
     */
    protected RecipeRun executeRecipe(
            Recipe recipe, LargeSourceSet sourceSet, ExecutionContext ctx) {
        return recipe.run(sourceSet, ctx);
    }

    private ExecutionContext defaultContext() {
        return new InMemoryExecutionContext(
                throwable -> logger.warn("Recipe execution error: " + throwable.getMessage()));
    }
}
