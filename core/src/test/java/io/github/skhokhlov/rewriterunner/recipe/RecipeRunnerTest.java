package io.github.skhokhlov.rewriterunner.recipe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.NoOpRunnerLogger;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.openrewrite.ExecutionContext;
import org.openrewrite.LargeSourceSet;
import org.openrewrite.Recipe;
import org.openrewrite.RecipeRun;

import java.util.List;

class RecipeRunnerTest {
    /**
     * Creates a {@link RecipeRunner} whose {@link RecipeRunner#executeRecipe} always throws {@code
     * error}. This simulates a {@link LinkageError} caused by a missing transitive dependency JAR
     * without needing a real broken classpath — the same subclass pattern used for {@link
     * io.github.skhokhlov.rewriterunner.lst.ProjectBuildStage} and {@link
     * io.github.skhokhlov.rewriterunner.lst.DependencyResolutionStage}.
     */
    private static RecipeRunner brokenRunner(LinkageError error) {
        return new RecipeRunner(NoOpRunnerLogger.INSTANCE) {
            @Override
            protected RecipeRun executeRecipe(
                    Recipe recipe, LargeSourceSet sourceSet, ExecutionContext ctx) {
                throw error;
            }
        };
    }

    /** Kotlin {@code runCatching { runner.run(Recipe.noop(), emptyList()) }.exceptionOrNull()}. */
    private static @Nullable Throwable runCatching(RecipeRunner runner) {
        try {
            runner.run(Recipe.noop(), List.of());
            return null;
        } catch (Throwable t) {
            return t;
        }
    }

    // ─── LinkageError handling ────────────────────────────────────────────────

    @Test
    @DisplayName("run wraps NoClassDefFoundError in IllegalStateException with actionable message")
    void runWrapsNoClassDefFoundErrorInIllegalStateExceptionWithActionableMessage() {
        // Regression: when a transitive dependency JAR is absent, the JVM throws
        // NoClassDefFoundError at execution time.  RecipeRunner must wrap it as
        // IllegalStateException with a message that tells the user what went wrong.
        RecipeRunner runner =
                brokenRunner(new NoClassDefFoundError("com/example/missing/SomeClass"));

        Throwable ex = runCatching(runner);

        assertTrue(ex != null, "Should throw when executeRecipe throws NoClassDefFoundError");
        assertTrue(
                ex instanceof IllegalStateException,
                "Should rethrow as IllegalStateException; got "
                        + ex.getClass().getName()
                        + ": "
                        + ex.getMessage());
        String msg = ex.getMessage() != null ? ex.getMessage() : "";
        assertTrue(
                msg.toLowerCase(java.util.Locale.ROOT).contains("dependency"),
                "Message should mention missing dependency: " + msg);
        assertTrue(
                msg.toLowerCase(java.util.Locale.ROOT).contains("--debug"),
                "Message should suggest --debug flag: " + msg);
        Throwable cause = ex.getCause();
        assertNotNull(cause, "IllegalStateException should have LinkageError as cause");
        assertTrue(
                cause instanceof LinkageError,
                "Cause should be a LinkageError; got " + cause.getClass().getName());
    }

    @Test
    @DisplayName("run wraps generic LinkageError in IllegalStateException")
    void runWrapsGenericLinkageErrorInIllegalStateException() {
        RecipeRunner runner =
                brokenRunner(new LinkageError("incompatible class version for com/example/Other"));

        Throwable ex = runCatching(runner);

        assertTrue(
                ex instanceof IllegalStateException,
                "LinkageError must be wrapped in IllegalStateException; got "
                        + (ex != null ? ex.getClass().getName() : null));
    }

    @Test
    @DisplayName("run preserves original LinkageError as the cause")
    void runPreservesOriginalLinkageErrorAsTheCause() {
        NoClassDefFoundError originalError = new NoClassDefFoundError("com/example/Missing");
        RecipeRunner runner = brokenRunner(originalError);

        Throwable result = runCatching(runner);

        IllegalStateException ex = result instanceof IllegalStateException ise ? ise : null;
        assertEquals(
                originalError,
                ex != null ? ex.getCause() : null,
                "Original LinkageError must be the cause");
    }
}
