package io.github.skhokhlov.rewriterunner.integration;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * A single Stage 0 plugin-execution scenario: project layout, recipe configuration, and expected
 * outcomes.
 *
 * <p>Consumed by both {@code PluginFirstIntegrationTest} (fake-wrapper lane, fast/offline) and
 * {@code PluginRealExecutionIntegrationTest} (real plugin lane, network-required).
 *
 * <p>Active recipes are sourced from {@code rewrite-core} (Apache 2.0) only — no {@code
 * org.openrewrite.recipe.*} artifacts. Adding a scenario that depends on a coordinate outside that
 * license envelope is a regression; vet the artifact's {@code LICENSE} before adding any new {@code
 * recipeArtifacts} entry.
 *
 * @param expectedAfterFiles Relative path → expected file content after the recipe apply step.
 * @param expectedDryRunDiffContains Substrings that must appear in {@code --dry-run --output diff}
 *     stdout.
 */
public record PluginScenario(
        String name,
        Consumer<Path> setUpProject,
        String activeRecipe,
        List<String> recipeArtifacts,
        Map<String, String> expectedAfterFiles,
        List<String> expectedDryRunDiffContains) {
    public PluginScenario(
            String name,
            Consumer<Path> setUpProject,
            String activeRecipe,
            Map<String, String> expectedAfterFiles,
            List<String> expectedDryRunDiffContains) {
        this(
                name,
                setUpProject,
                activeRecipe,
                List.of(),
                expectedAfterFiles,
                expectedDryRunDiffContains);
    }

    public PluginScenario withRecipeArtifacts(List<String> recipeArtifacts) {
        return new PluginScenario(
                name,
                setUpProject,
                activeRecipe,
                recipeArtifacts,
                expectedAfterFiles,
                expectedDryRunDiffContains);
    }
}
