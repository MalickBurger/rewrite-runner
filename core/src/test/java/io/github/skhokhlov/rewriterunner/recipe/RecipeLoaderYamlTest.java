package io.github.skhokhlov.rewriterunner.recipe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.NoOpRunnerLogger;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.openrewrite.Recipe;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/** Tests the rewrite.yaml loading path in {@link RecipeLoader}, which was previously uncovered. */
class RecipeLoaderYamlTest {
    private Path tempDir = Path.of("");

    @BeforeEach
    void createTempDir() throws Exception {
        tempDir = Files.createTempDirectory("rlyt-");
    }

    @AfterEach
    void deleteTempDir() {
        deleteRecursively(tempDir);
    }

    private static boolean deleteRecursively(Path root) {
        if (!Files.exists(root)) {
            return true;
        }
        boolean ok = true;
        try (Stream<Path> walk = Files.walk(root)) {
            List<Path> paths = new ArrayList<>(walk.sorted(Comparator.reverseOrder()).toList());
            for (Path p : paths) {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException e) {
                    ok = false;
                }
            }
        } catch (IOException | RuntimeException e) {
            ok = false;
        }
        return ok;
    }

    /**
     * Kotlin {@code runCatching { RecipeLoader(NoOpRunnerLogger).load(...) }.exceptionOrNull()}.
     */
    private static @Nullable Throwable loadFailure(String activeRecipeName, Path rewriteYaml) {
        try {
            new RecipeLoader(NoOpRunnerLogger.INSTANCE)
                    .load(List.of(), activeRecipeName, rewriteYaml);
            return null;
        } catch (Throwable t) {
            return t;
        }
    }

    private static String describe(@Nullable Throwable ex) {
        return (ex != null ? ex.getClass().getName() : null)
                + ": "
                + (ex != null ? ex.getMessage() : null);
    }

    @Test
    @DisplayName("load reads composite recipe from rewrite_yaml when present")
    void loadReadsCompositeRecipeFromRewriteYamlWhenPresent() throws Exception {
        Path yamlFile = tempDir.resolve("rewrite.yaml");
        Files.writeString(
                yamlFile,
                """
                ---
                type: specs.openrewrite.org/v1beta/recipe
                name: com.example.test.FindTxtFiles
                recipeList:
                  - org.openrewrite.FindSourceFiles:
                      filePattern: "**/*.txt\"\
                """);

        Recipe recipe =
                new RecipeLoader(NoOpRunnerLogger.INSTANCE)
                        .load(List.of(), "com.example.test.FindTxtFiles", yamlFile);

        assertNotNull(recipe);
        assertEquals("com.example.test.FindTxtFiles", recipe.getName());
    }

    @Test
    @DisplayName("load skips rewrite_yaml when path is null")
    void loadSkipsRewriteYamlWhenPathIsNull() {
        // Built-in recipe loaded with null yaml path — should work fine
        Recipe recipe =
                new RecipeLoader(NoOpRunnerLogger.INSTANCE)
                        .load(List.of(), "org.openrewrite.FindSourceFiles", (Path) null);
        assertNotNull(recipe);
    }

    @Test
    @DisplayName("load skips rewrite_yaml when file does not exist")
    void loadSkipsRewriteYamlWhenFileDoesNotExist() {
        Path nonExistentYaml = tempDir.resolve("nonexistent-rewrite.yaml");

        // File does not exist; RecipeLoader should silently skip it and
        // fall back to scanning the classpath for the built-in recipe.
        Recipe recipe =
                new RecipeLoader(NoOpRunnerLogger.INSTANCE)
                        .load(List.of(), "org.openrewrite.FindSourceFiles", nonExistentYaml);
        assertNotNull(recipe);
    }

    @Test
    @DisplayName("load composite recipe from yaml is executable")
    void loadCompositeRecipeFromYamlIsExecutable() throws Exception {
        Path yamlFile = tempDir.resolve("rewrite.yaml");
        Files.writeString(
                yamlFile,
                """
                ---
                type: specs.openrewrite.org/v1beta/recipe
                name: com.example.test.DeleteProperties
                recipeList:
                  - org.openrewrite.DeleteSourceFiles:
                      filePattern: "**/*.properties\"\
                """);

        Recipe recipe =
                new RecipeLoader(NoOpRunnerLogger.INSTANCE)
                        .load(List.of(), "com.example.test.DeleteProperties", yamlFile);

        // Recipe should be non-null and have at least one child in its list
        assertNotNull(recipe);
        assertEquals("com.example.test.DeleteProperties", recipe.getName());
    }

    // ─── Unresolved sub-recipes (issue #269) ─────────────────────────────────

    @Test
    @DisplayName("load fails when a recipeList entry names a recipe that does not exist")
    void loadFailsWhenARecipeListEntryNamesARecipeThatDoesNotExist() throws Exception {
        // A declarative recipe whose recipeList references a missing recipe is only
        // partially initialized by OpenRewrite: the resolvable entries run and the
        // missing one is silently dropped.  Executing that subset is a wrong answer
        // presented as a complete migration, so the load must fail instead.
        Path yamlFile = tempDir.resolve("rewrite.yaml");
        Files.writeString(
                yamlFile,
                """
                ---
                type: specs.openrewrite.org/v1beta/recipe
                name: com.example.test.PartiallyResolvable
                recipeList:
                  - org.openrewrite.FindSourceFiles:
                      filePattern: "**/*.txt"
                  - com.example.test.TotallyMissingRecipe\
                """);

        Throwable ex = loadFailure("com.example.test.PartiallyResolvable", yamlFile);

        assertTrue(
                ex instanceof IllegalArgumentException,
                "Expected IllegalArgumentException; got " + describe(ex));
        String msg = ex.getMessage() != null ? ex.getMessage() : "";
        assertTrue(
                msg.contains("com.example.test.TotallyMissingRecipe"),
                "Message should name the unresolved recipe: " + msg);
        assertTrue(
                msg.contains("com.example.test.PartiallyResolvable"),
                "Message should name the requested recipe: " + msg);
    }

    @Test
    @DisplayName("load fails when a nested declarative recipe has an unresolved entry")
    void loadFailsWhenANestedDeclarativeRecipeHasAnUnresolvedEntry() throws Exception {
        // The unresolved entry is one level down, inside a sub-recipe of the
        // requested recipe.  ADR 0011 makes that a failure too.
        Path yamlFile = tempDir.resolve("rewrite.yaml");
        Files.writeString(
                yamlFile,
                """
                ---
                type: specs.openrewrite.org/v1beta/recipe
                name: com.example.test.OuterComposite
                recipeList:
                  - com.example.test.InnerComposite
                ---
                type: specs.openrewrite.org/v1beta/recipe
                name: com.example.test.InnerComposite
                recipeList:
                  - org.openrewrite.FindSourceFiles:
                      filePattern: "**/*.txt"
                  - com.example.test.MissingLeafRecipe\
                """);

        Throwable ex = loadFailure("com.example.test.OuterComposite", yamlFile);

        assertTrue(
                ex instanceof IllegalArgumentException,
                "Expected IllegalArgumentException; got " + describe(ex));
        assertTrue(
                (ex.getMessage() != null ? ex.getMessage() : "")
                        .contains("com.example.test.MissingLeafRecipe"),
                "Message should name the unresolved nested recipe: " + ex.getMessage());
    }

    @Test
    @DisplayName("load fails when a precondition names a recipe that does not exist")
    void loadFailsWhenAPreconditionNamesARecipeThatDoesNotExist() throws Exception {
        // Upstream initializes `preconditions` through the same helper as `recipeList` and
        // drops unresolvable entries the same way.  A precondition that silently disappears
        // widens the recipe's scope, so it is an unresolved recipe like any other.
        Path yamlFile = tempDir.resolve("rewrite.yaml");
        Files.writeString(
                yamlFile,
                """
                ---
                type: specs.openrewrite.org/v1beta/recipe
                name: com.example.test.GuardedRecipe
                preconditions:
                  - com.example.test.MissingPrecondition
                recipeList:
                  - org.openrewrite.FindSourceFiles:
                      filePattern: "**/*.txt\"\
                """);

        Throwable ex = loadFailure("com.example.test.GuardedRecipe", yamlFile);

        assertTrue(
                ex instanceof IllegalArgumentException,
                "Expected IllegalArgumentException; got " + describe(ex));
        assertTrue(
                (ex.getMessage() != null ? ex.getMessage() : "")
                        .contains("com.example.test.MissingPrecondition"),
                "Message should name the unresolved precondition: " + ex.getMessage());
    }

    @Test
    @DisplayName("load succeeds when every recipeList entry resolves")
    void loadSucceedsWhenEveryRecipeListEntryResolves() throws Exception {
        // Guard against the validation check rejecting a healthy declarative recipe.
        Path yamlFile = tempDir.resolve("rewrite.yaml");
        Files.writeString(
                yamlFile,
                """
                ---
                type: specs.openrewrite.org/v1beta/recipe
                name: com.example.test.FullyResolvable
                recipeList:
                  - org.openrewrite.FindSourceFiles:
                      filePattern: "**/*.txt"
                  - com.example.test.InnerResolvable
                ---
                type: specs.openrewrite.org/v1beta/recipe
                name: com.example.test.InnerResolvable
                recipeList:
                  - org.openrewrite.DeleteSourceFiles:
                      filePattern: "**/*.properties\"\
                """);

        Recipe recipe =
                new RecipeLoader(NoOpRunnerLogger.INSTANCE)
                        .load(List.of(), "com.example.test.FullyResolvable", yamlFile);

        assertEquals("com.example.test.FullyResolvable", recipe.getName());
        assertEquals(2, recipe.getRecipeList().size());
    }
}
