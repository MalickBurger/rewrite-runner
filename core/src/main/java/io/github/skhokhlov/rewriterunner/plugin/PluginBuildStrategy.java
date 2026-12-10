package io.github.skhokhlov.rewriterunner.plugin;

import io.github.skhokhlov.rewriterunner.config.RepositoryConfig;

import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.List;

/** Internal API: not part of the supported library surface. */
public interface PluginBuildStrategy {
    /**
     * Invoke the project's native OpenRewrite plugin (Maven or Gradle) with the given recipe
     * configuration.
     *
     * @param projectDir Directory the build command runs in. For a root-level invocation this is
     *     the repository root; for an orphan (root-less monorepo) build unit it is the unit's
     *     subdirectory.
     * @param rootDir Repository root used to rebase diff paths and to resolve a fallback build
     *     wrapper when {@code projectDir} (a subdir unit) carries none. Defaults to {@code
     *     projectDir} so root-level callers are unaffected.
     * @param excludePaths Glob patterns of files to exclude from parsing. Forwarded to the upstream
     *     plugin in its native format (Maven: {@code -Drewrite.exclusions=…}; Gradle: {@code
     *     exclusion(...)} DSL calls in the init script). Empty list means no exclusion.
     * @param plainTextMasks Glob patterns of otherwise-unhandled files to parse as plain text.
     *     Forwarded to the upstream plugin in its native format. Empty list means no explicit
     *     override at the strategy layer; {@link io.github.skhokhlov.rewriterunner.RewriteRunner}
     *     resolves this to the upstream defaults before Stage 0.
     */
    PluginRunResult run(
            Path projectDir,
            Path rootDir,
            String activeRecipe,
            List<String> recipeArtifacts,
            @Nullable Path rewriteConfig,
            @Nullable String rewriteConfigContent,
            boolean dryRun,
            boolean includeMavenCentral,
            List<RepositoryConfig> artifactRepositories,
            List<String> excludePaths,
            List<String> plainTextMasks);

    /**
     * {@link #run(Path, Path, String, List, Path, String, boolean, boolean, List, List, List)} with
     * {@code rootDir = projectDir} and no exclusions or plain-text masks.
     */
    default PluginRunResult run(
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
}
