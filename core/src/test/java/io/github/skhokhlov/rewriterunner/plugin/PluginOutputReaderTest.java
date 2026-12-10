package io.github.skhokhlov.rewriterunner.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;

class PluginOutputReaderTest {
    @Test
    @DisplayName("reads estimate time saved duration from plugin output")
    void readsEstimateTimeSavedDurationFromPluginOutput() throws Exception {
        assertEquals(
                Duration.ofHours(1).plusMinutes(2).plusSeconds(3),
                PluginOutputReader.estimatedTimeSaved(
                        """
                        [WARNING] Results:
                        [WARNING] Estimate time saved: 1h 2m 3s\
                        """));
    }

    @Test
    @DisplayName("uses the last estimate when dry-run and apply output are both present")
    void usesTheLastEstimateWhenDryRunAndApplyOutputAreBothPresent() throws Exception {
        assertEquals(
                Duration.ofMinutes(7),
                PluginOutputReader.estimatedTimeSaved(
                        """
                        Estimate time saved: 5m
                        Please review and commit the results.
                        Estimate time saved: 7m\
                        """));
    }

    @Test
    @DisplayName("returns null when no plugin estimate is present")
    void returnsNullWhenNoPluginEstimateIsPresent() throws Exception {
        assertNull(PluginOutputReader.estimatedTimeSaved("No changes produced."));
    }

    // The marker strings below are pinned literals lifted from the plugin versions this
    // project ships against — `recipe '<fqn>' does not exist.` and `Recipe(s) not found: %s`
    // from rewrite-core's DeclarativeRecipe/Environment, and the activateRecipe(s) /
    // "No recipes were activated." lines from AbstractRewriteBaseRunMojo (Maven) and
    // DefaultProjectParser (Gradle). Anchoring on the exact upstream text is what keeps
    // ordinary verbose build output from tripping the check.
    @Test
    @DisplayName("reports a declarative sub-recipe that upstream could not resolve")
    void reportsADeclarativeSubRecipeThatUpstreamCouldNotResolve() throws Exception {
        String reason =
                PluginOutputReader.unresolvedRecipeFailure(
                        """
                        [INFO] Using active recipe(s) [demo.BrokenComposite]
                        [ERROR] Recipe validation error in demo.BrokenComposite for property demo.BrokenComposite.recipeList[1]: recipe 'com.example.TotallyMissingRecipe' does not exist.
                        [ERROR] Recipe validation errors detected as part of one or more activeRecipe(s). Execution will continue regardless.
                        [INFO] BUILD SUCCESS\
                        """,
                        "Maven rewrite:dryRun");

        assertNotNull(reason);
        assertTrue(reason.contains("Maven rewrite:dryRun"), reason);
        assertTrue(reason.contains("com.example.TotallyMissingRecipe"), reason);
    }

    @Test
    @DisplayName("reports every distinct missing sub-recipe exactly once")
    void reportsEveryDistinctMissingSubRecipeExactlyOnce() throws Exception {
        String reason =
                PluginOutputReader.unresolvedRecipeFailure(
                        """
                        [ERROR] recipe 'com.example.MissingOne' does not exist.
                        [ERROR] recipe 'com.example.MissingTwo' does not exist.
                        [ERROR] recipe 'com.example.MissingOne' does not exist.\
                        """,
                        "Gradle rewriteDryRun");

        assertNotNull(reason);
        assertEquals(
                "Gradle rewriteDryRun exited 0 but did not resolve recipe(s): "
                        + "com.example.MissingOne, com.example.MissingTwo",
                reason);
    }

    @Test
    @DisplayName("reports names from Recipe(s) not found without the Did you mean suggestion")
    void reportsNamesFromRecipeSNotFoundWithoutTheDidYouMeanSuggestion() throws Exception {
        String reason =
                PluginOutputReader.unresolvedRecipeFailure(
                        """
                        Recipe(s) not found: com.example.Missing, com.example.AlsoMissing
                        Did you mean: com.example.Present, com.example.AlsoPresent\
                        """,
                        "Gradle rewriteDryRun");

        assertNotNull(reason);
        assertTrue(reason.contains("com.example.Missing"), reason);
        assertTrue(reason.contains("com.example.AlsoMissing"), reason);
        assertTrue(!reason.contains("com.example.Present"), reason);
    }

    // "No recipes were activated." is a real upstream marker but is deliberately excluded:
    // `gradlew rewriteDryRun` matches that task in every project that has it, so a repository
    // whose own build applies the rewrite plugin to subprojects without an activeRecipe would
    // log it and permanently lose Stage 0. See the constant's KDoc and issue #181.
    @Test
    @DisplayName("ignores the no-recipes-activated warning that other projects' tasks can emit")
    void ignoresTheNoRecipesActivatedWarningThatOtherProjectsTasksCanEmit() throws Exception {
        assertNull(
                PluginOutputReader.unresolvedRecipeFailure(
                        """
                        > Task :sub:rewriteDryRun
                        No recipes were activated. Activate a recipe with rewrite.activeRecipe(...)
                        BUILD SUCCESSFUL\
                        """,
                        "Gradle rewriteDryRun"));
    }

    @Test
    @DisplayName("reports unnamed validation failures without claiming a recipe is missing")
    void reportsUnnamedValidationFailuresWithoutClaimingARecipeIsMissing() throws Exception {
        String reason =
                PluginOutputReader.unresolvedRecipeFailure(
                        "[ERROR] Recipe validation errors detected as part of one or more "
                                + "activeRecipe(s). Execution will continue regardless.",
                        "Gradle rewriteDryRun");

        assertEquals("Gradle rewriteDryRun exited 0 but reported recipe validation errors", reason);
    }

    @Test
    @DisplayName("returns null for verbose plugin output that resolved every recipe")
    void returnsNullForVerbosePluginOutputThatResolvedEveryRecipe() throws Exception {
        assertNull(
                PluginOutputReader.unresolvedRecipeFailure(
                        """
                        > Task :rewriteDryRun
                        Using active recipe(s) [com.example.integration.FindAndReplace]
                        Validating active recipes
                        Scanning sources in project test
                        Report available: build/reports/rewrite/rewrite.patch
                        Estimate time saved: 5m
                        BUILD SUCCESSFUL\
                        """,
                        "Gradle rewriteDryRun"));
    }
}
