package io.github.skhokhlov.rewriterunner.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.config.RepositoryConfig;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;

class PluginRecipeRunnerTest {
    private Path projectDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("prr-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
    }

    private static PluginBuildStrategy strategy(PluginRunResult result) {
        return new PluginBuildStrategy() {
            @Override
            public PluginRunResult run(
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
                    List<String> plainTextMasks) {
                return result;
            }
        };
    }

    /** Returns a per-directory result so multi-unit orphan dispatch can be asserted. */
    private static PluginBuildStrategy dispatchingStrategy(Function<Path, PluginRunResult> byDir) {
        return new PluginBuildStrategy() {
            @Override
            public PluginRunResult run(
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
                    List<String> plainTextMasks) {
                return byDir.apply(projectDir);
            }
        };
    }

    /** Records the parameters each strategy invocation received. */
    private static final class CapturingStrategy implements PluginBuildStrategy {
        private final PluginRunResult result;
        private @Nullable List<String> lastExcludePaths = null;
        private @Nullable List<String> lastPlainTextMasks = null;
        private @Nullable Path lastRewriteConfig = null;
        private int callCount = 0;

        CapturingStrategy(PluginRunResult result) {
            this.result = result;
        }

        @Override
        public PluginRunResult run(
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
                List<String> plainTextMasks) {
            callCount++;
            lastExcludePaths = excludePaths;
            lastPlainTextMasks = plainTextMasks;
            lastRewriteConfig = rewriteConfig;
            return result;
        }
    }

    @Test
    @DisplayName("skips when no build tool is present")
    void skipsWhenNoBuildToolIsPresent() throws Exception {
        PluginRecipeRunner runner =
                new PluginRecipeRunner(
                        strategy(PluginRunResult.NoChanges.INSTANCE),
                        strategy(PluginRunResult.NoChanges.INSTANCE));

        PluginRunResult result =
                runner.run(
                        projectDir,
                        "com.example.Recipe",
                        List.of(),
                        null,
                        null,
                        true,
                        true,
                        List.of());

        assertInstanceOf(PluginRunResult.Skipped.class, result);
    }

    @Test
    @DisplayName("tries maven when gradle fails")
    void triesMavenWhenGradleFails() throws Exception {
        Files.writeString(projectDir.resolve("build.gradle.kts"), "");
        Files.writeString(projectDir.resolve("pom.xml"), "<project/>");

        PluginRunResult result =
                new PluginRecipeRunner(
                                strategy(new PluginRunResult.Failed("gradle failed")),
                                strategy(PluginRunResult.NoChanges.INSTANCE))
                        .run(
                                projectDir,
                                "com.example.Recipe",
                                List.of(),
                                null,
                                null,
                                true,
                                true,
                                List.of());

        assertInstanceOf(PluginRunResult.NoChanges.class, result);
    }

    @Test
    @DisplayName("returns combined failures when every detected tool fails")
    void returnsCombinedFailuresWhenEveryDetectedToolFails() throws Exception {
        Files.writeString(projectDir.resolve("build.gradle.kts"), "");
        Files.writeString(projectDir.resolve("pom.xml"), "<project/>");

        PluginRunResult result =
                new PluginRecipeRunner(
                                strategy(new PluginRunResult.Failed("gradle failed")),
                                strategy(new PluginRunResult.Failed("maven failed")))
                        .run(
                                projectDir,
                                "com.example.Recipe",
                                List.of(),
                                null,
                                null,
                                true,
                                true,
                                List.of());

        assertEquals(new PluginRunResult.Failed("gradle failed ; maven failed"), result);
    }

    @Test
    @DisplayName("forwards excludePaths to the Gradle strategy")
    void forwardsExcludePathsToTheGradleStrategy() throws Exception {
        Files.writeString(projectDir.resolve("build.gradle.kts"), "");

        CapturingStrategy gradle = new CapturingStrategy(PluginRunResult.NoChanges.INSTANCE);
        CapturingStrategy maven = new CapturingStrategy(PluginRunResult.NoChanges.INSTANCE);

        new PluginRecipeRunner(gradle, maven)
                .run(
                        projectDir,
                        "com.example.Recipe",
                        List.of(),
                        null,
                        null,
                        true,
                        true,
                        List.of(),
                        List.of("**/generated/**", "**/*.md"));

        assertEquals(1, gradle.callCount);
        assertEquals(List.of("**/generated/**", "**/*.md"), gradle.lastExcludePaths);
    }

    @Test
    @DisplayName("forwards plainTextMasks to the Gradle strategy")
    void forwardsPlainTextMasksToTheGradleStrategy() throws Exception {
        Files.writeString(projectDir.resolve("build.gradle.kts"), "");

        CapturingStrategy gradle = new CapturingStrategy(PluginRunResult.NoChanges.INSTANCE);
        CapturingStrategy maven = new CapturingStrategy(PluginRunResult.NoChanges.INSTANCE);

        new PluginRecipeRunner(gradle, maven)
                .run(
                        projectDir,
                        "com.example.Recipe",
                        List.of(),
                        null,
                        null,
                        true,
                        true,
                        List.of(),
                        List.of(),
                        List.of("**/CODEOWNERS", "**/*.txt"));

        assertEquals(1, gradle.callCount);
        assertEquals(List.of("**/CODEOWNERS", "**/*.txt"), gradle.lastPlainTextMasks);
    }

    @Test
    @DisplayName("forwards excludePaths to the Maven strategy when Gradle fails")
    void forwardsExcludePathsToTheMavenStrategyWhenGradleFails() throws Exception {
        Files.writeString(projectDir.resolve("build.gradle.kts"), "");
        Files.writeString(projectDir.resolve("pom.xml"), "<project/>");

        CapturingStrategy gradle =
                new CapturingStrategy(new PluginRunResult.Failed("gradle failed"));
        CapturingStrategy maven = new CapturingStrategy(PluginRunResult.NoChanges.INSTANCE);

        new PluginRecipeRunner(gradle, maven)
                .run(
                        projectDir,
                        "com.example.Recipe",
                        List.of(),
                        null,
                        null,
                        true,
                        true,
                        List.of(),
                        List.of("src/test/**"));

        assertEquals(1, gradle.callCount);
        assertEquals(List.of("src/test/**"), gradle.lastExcludePaths);
        assertEquals(1, maven.callCount);
        assertEquals(List.of("src/test/**"), maven.lastExcludePaths);
    }

    @Test
    @DisplayName("forwards plainTextMasks to the Maven strategy when Gradle fails")
    void forwardsPlainTextMasksToTheMavenStrategyWhenGradleFails() throws Exception {
        Files.writeString(projectDir.resolve("build.gradle.kts"), "");
        Files.writeString(projectDir.resolve("pom.xml"), "<project/>");

        CapturingStrategy gradle =
                new CapturingStrategy(new PluginRunResult.Failed("gradle failed"));
        CapturingStrategy maven = new CapturingStrategy(PluginRunResult.NoChanges.INSTANCE);

        new PluginRecipeRunner(gradle, maven)
                .run(
                        projectDir,
                        "com.example.Recipe",
                        List.of(),
                        null,
                        null,
                        true,
                        true,
                        List.of(),
                        List.of(),
                        List.of("**/CODEOWNERS"));

        assertEquals(1, gradle.callCount);
        assertEquals(List.of("**/CODEOWNERS"), gradle.lastPlainTextMasks);
        assertEquals(1, maven.callCount);
        assertEquals(List.of("**/CODEOWNERS"), maven.lastPlainTextMasks);
    }

    private static PluginRunResult successWith(String path) {
        return new PluginRunResult.Success(
                List.of(Path.of(path)), Map.of(Path.of(path), "diff for " + path), null);
    }

    @Test
    @DisplayName("runs the plugin in each orphan unit when the root has no build file")
    void runsThePluginInEachOrphanUnitWhenTheRootHasNoBuildFile() throws Exception {
        Files.createDirectories(projectDir.resolve("svc-a"));
        Files.createDirectories(projectDir.resolve("svc-b"));
        Files.writeString(projectDir.resolve("svc-a/build.gradle.kts"), "");
        Files.writeString(projectDir.resolve("svc-b/pom.xml"), "<project/>");

        List<Path> invokedDirs = new ArrayList<>();
        PluginBuildStrategy gradle =
                dispatchingStrategy(dir -> {
                    invokedDirs.add(dir);
                    return successWith("svc-a/Foo.java");
                });
        PluginBuildStrategy maven =
                dispatchingStrategy(dir -> {
                    invokedDirs.add(dir);
                    return successWith("svc-b/Bar.java");
                });

        PluginRunResult result =
                new PluginRecipeRunner(gradle, maven)
                        .run(
                                projectDir,
                                "com.example.Recipe",
                                List.of(),
                                null,
                                null,
                                true,
                                true,
                                List.of());

        PluginRunResult.Success success = assertInstanceOf(PluginRunResult.Success.class, result);
        assertEquals(
                Set.of(Path.of("svc-a/Foo.java"), Path.of("svc-b/Bar.java")),
                success.diffs().keySet());
        assertEquals(
                Set.of(projectDir.resolve("svc-a"), projectDir.resolve("svc-b")),
                new LinkedHashSet<>(invokedDirs));
    }

    @Test
    @DisplayName("returns Partial when one orphan unit fails and another succeeds")
    void returnsPartialWhenOneOrphanUnitFailsAndAnotherSucceeds() throws Exception {
        Files.createDirectories(projectDir.resolve("svc-a"));
        Files.createDirectories(projectDir.resolve("svc-b"));
        Files.writeString(projectDir.resolve("svc-a/build.gradle.kts"), "");
        Files.writeString(projectDir.resolve("svc-b/pom.xml"), "<project/>");

        PluginBuildStrategy gradle = dispatchingStrategy(dir -> successWith("svc-a/Foo.java"));
        PluginBuildStrategy maven =
                dispatchingStrategy(dir -> new PluginRunResult.Failed("maven blew up"));

        PluginRunResult result =
                new PluginRecipeRunner(gradle, maven)
                        .run(
                                projectDir,
                                "com.example.Recipe",
                                List.of(),
                                null,
                                null,
                                true,
                                true,
                                List.of());

        PluginRunResult.Partial partial = assertInstanceOf(PluginRunResult.Partial.class, result);
        assertEquals(Set.of(Path.of("svc-a/Foo.java")), partial.diffs().keySet());
        assertEquals(1, partial.failures().size());
        assertTrue(single(partial.failures()).contains("maven blew up"));
    }

    @Test
    @DisplayName("aggregates NoChanges across orphan units as NoChanges")
    void aggregatesNoChangesAcrossOrphanUnitsAsNoChanges() throws Exception {
        Files.createDirectories(projectDir.resolve("svc-a"));
        Files.createDirectories(projectDir.resolve("svc-b"));
        Files.writeString(projectDir.resolve("svc-a/build.gradle.kts"), "");
        Files.writeString(projectDir.resolve("svc-b/build.gradle.kts"), "");

        PluginBuildStrategy gradle = dispatchingStrategy(dir -> PluginRunResult.NoChanges.INSTANCE);
        PluginBuildStrategy maven = dispatchingStrategy(dir -> PluginRunResult.NoChanges.INSTANCE);

        PluginRunResult result =
                new PluginRecipeRunner(gradle, maven)
                        .run(
                                projectDir,
                                "com.example.Recipe",
                                List.of(),
                                null,
                                null,
                                true,
                                true,
                                List.of());

        assertInstanceOf(PluginRunResult.NoChanges.class, result);
    }

    @Test
    @DisplayName("does not discover subdirs when the root has a build file")
    void doesNotDiscoverSubdirsWhenTheRootHasABuildFile() throws Exception {
        Files.writeString(projectDir.resolve("build.gradle.kts"), "");
        Files.createDirectories(projectDir.resolve("svc-a"));
        Files.writeString(projectDir.resolve("svc-a/pom.xml"), "<project/>");

        List<Path> invokedDirs = new ArrayList<>();
        PluginBuildStrategy gradle =
                dispatchingStrategy(dir -> {
                    invokedDirs.add(dir);
                    return PluginRunResult.NoChanges.INSTANCE;
                });
        PluginBuildStrategy maven =
                dispatchingStrategy(dir -> {
                    invokedDirs.add(dir);
                    return PluginRunResult.NoChanges.INSTANCE;
                });

        new PluginRecipeRunner(gradle, maven)
                .run(
                        projectDir,
                        "com.example.Recipe",
                        List.of(),
                        null,
                        null,
                        true,
                        true,
                        List.of());

        assertEquals(List.of(projectDir), invokedDirs);
    }

    @Test
    @DisplayName("resolves the implicit root rewrite.yaml for orphan units")
    void resolvesTheImplicitRootRewriteYamlForOrphanUnits() throws Exception {
        Files.createDirectories(projectDir.resolve("svc-a"));
        Files.writeString(projectDir.resolve("svc-a/build.gradle.kts"), "");
        Path rootConfig = projectDir.resolve("rewrite.yaml");
        Files.writeString(rootConfig, "type: specs.openrewrite.org/v1beta/recipe\n");

        CapturingStrategy gradle = new CapturingStrategy(PluginRunResult.NoChanges.INSTANCE);
        CapturingStrategy maven = new CapturingStrategy(PluginRunResult.NoChanges.INSTANCE);

        new PluginRecipeRunner(gradle, maven)
                .run(
                        projectDir,
                        "com.example.Recipe",
                        List.of(),
                        null,
                        null,
                        true,
                        true,
                        List.of());

        // The plugin runs from svc-a, so the repository-root rewrite.yaml must be passed
        // explicitly — otherwise the recipe defined there is never loaded.
        assertEquals(1, gradle.callCount);
        assertEquals(rootConfig, gradle.lastRewriteConfig);
    }

    @Test
    @DisplayName("does not override an explicit rewriteConfig for orphan units")
    void doesNotOverrideAnExplicitRewriteConfigForOrphanUnits() throws Exception {
        Files.createDirectories(projectDir.resolve("svc-a"));
        Files.writeString(projectDir.resolve("svc-a/build.gradle.kts"), "");
        Files.writeString(projectDir.resolve("rewrite.yaml"), "# implicit root config\n");
        Path explicit = projectDir.resolve("custom.yaml");
        Files.writeString(explicit, "type: specs.openrewrite.org/v1beta/recipe\n");

        CapturingStrategy gradle = new CapturingStrategy(PluginRunResult.NoChanges.INSTANCE);
        CapturingStrategy maven = new CapturingStrategy(PluginRunResult.NoChanges.INSTANCE);

        new PluginRecipeRunner(gradle, maven)
                .run(
                        projectDir,
                        "com.example.Recipe",
                        List.of(),
                        explicit,
                        null,
                        true,
                        true,
                        List.of());

        assertEquals(explicit, gradle.lastRewriteConfig);
    }

    @Test
    @DisplayName("rebases unit-anchored exclude and plain-text globs for orphan units")
    void rebasesUnitAnchoredExcludeAndPlainTextGlobsForOrphanUnits() throws Exception {
        Files.createDirectories(projectDir.resolve("svc-a"));
        Files.writeString(projectDir.resolve("svc-a/build.gradle.kts"), "");

        CapturingStrategy gradle = new CapturingStrategy(PluginRunResult.NoChanges.INSTANCE);
        CapturingStrategy maven = new CapturingStrategy(PluginRunResult.NoChanges.INSTANCE);

        new PluginRecipeRunner(gradle, maven)
                .run(
                        projectDir,
                        "com.example.Recipe",
                        List.of(),
                        null,
                        null,
                        true,
                        true,
                        List.of(),
                        List.of("svc-a/generated/**", "**/*.md"),
                        List.of("svc-a/notes/*.txt", "**/CODEOWNERS"));

        // Unit-anchored patterns lose the unit prefix so they match against the paths the
        // plugin sees from inside svc-a; globs that match anywhere are left untouched.
        assertEquals(List.of("generated/**", "**/*.md"), gradle.lastExcludePaths);
        assertEquals(List.of("notes/*.txt", "**/CODEOWNERS"), gradle.lastPlainTextMasks);
    }

    /** Kotlin's {@code List.single()}. */
    private static <T> T single(List<T> list) {
        if (list.size() != 1) {
            throw new IllegalArgumentException("List has " + list.size() + " elements.");
        }
        return list.get(0);
    }

    /** Kotlin's {@code File.deleteRecursively()}: best effort, never throws. */
    private static boolean deleteRecursively(Path root) {
        if (!Files.exists(root)) {
            return true;
        }
        boolean[] ok = {true};
        try (Stream<Path> paths = Files.walk(root)) {
            paths.sorted(Comparator.reverseOrder())
                    .forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (IOException e) {
                            ok[0] = false;
                        }
                    });
        } catch (IOException e) {
            return false;
        }
        return ok[0];
    }
}
