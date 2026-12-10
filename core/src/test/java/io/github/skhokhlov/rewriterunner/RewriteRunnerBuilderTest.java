package io.github.skhokhlov.rewriterunner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.List;

class RewriteRunnerBuilderTest {
    private Path tempDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        tempDir = Files.createTempDirectory("orrbt-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(tempDir);
    }

    // ── Build-time validation ────────────────────────────────────────────────

    @Test
    @DisplayName("build throws when activeRecipe is blank")
    void buildThrowsWhenActiveRecipeIsBlank() {
        assertThrows(
                IllegalStateException.class,
                () -> RewriteRunner.builder().projectDir(tempDir).build());
    }

    @Test
    @DisplayName("build succeeds and returns non-null runner")
    void buildSucceedsAndReturnsNonNullRunner() {
        RewriteRunner runner =
                RewriteRunner.builder()
                        .projectDir(tempDir)
                        .activeRecipe("org.openrewrite.FindSourceFiles")
                        .build();
        assertNotNull(runner);
    }

    // ── Property storage: each setter persists its value ────────────────────

    @Test
    @DisplayName("builder stores projectDir")
    void builderStoresProjectDir() {
        RewriteRunner.Builder builder = RewriteRunner.builder().projectDir(tempDir);
        assertEquals(tempDir, builder.projectDir);
    }

    @Test
    @DisplayName("builder stores activeRecipe")
    void builderStoresActiveRecipe() {
        RewriteRunner.Builder builder =
                RewriteRunner.builder().activeRecipe("org.openrewrite.FindSourceFiles");
        assertEquals("org.openrewrite.FindSourceFiles", builder.activeRecipe);
    }

    @Test
    @DisplayName("recipeArtifact accumulates coordinates in order")
    void recipeArtifactAccumulatesCoordinatesInOrder() {
        RewriteRunner.Builder builder =
                RewriteRunner.builder()
                        .projectDir(tempDir)
                        .activeRecipe("org.openrewrite.FindSourceFiles")
                        .recipeArtifact("com.example:recipe-a:1.0")
                        .recipeArtifact("com.example:recipe-b:2.0");
        assertEquals(
                List.of("com.example:recipe-a:1.0", "com.example:recipe-b:2.0"),
                builder.recipeArtifacts);
    }

    @Test
    @DisplayName("recipeArtifacts replaces the full list including previously accumulated entries")
    void recipeArtifactsReplacesTheFullListIncludingPreviouslyAccumulatedEntries() {
        List<String> replacement = List.of("com.example:lib-a:1.0", "com.example:lib-b:1.0");
        RewriteRunner.Builder builder =
                RewriteRunner.builder()
                        .projectDir(tempDir)
                        .activeRecipe("org.openrewrite.FindSourceFiles")
                        .recipeArtifact("com.example:old:9.9")
                        .recipeArtifacts(replacement);
        assertEquals(replacement, builder.recipeArtifacts);
    }

    @Test
    @DisplayName("builder stores rewriteConfig path")
    void builderStoresRewriteConfigPath() {
        Path configPath = tempDir.resolve("rewrite.yaml");
        RewriteRunner.Builder builder =
                RewriteRunner.builder()
                        .projectDir(tempDir)
                        .activeRecipe("org.openrewrite.FindSourceFiles")
                        .rewriteConfig(configPath);
        assertEquals(configPath, builder.rewriteConfig);
    }

    @Test
    @DisplayName("builder stores cacheDir path")
    void builderStoresCacheDirPath() {
        Path cache = tempDir.resolve("cache");
        RewriteRunner.Builder builder =
                RewriteRunner.builder()
                        .projectDir(tempDir)
                        .activeRecipe("org.openrewrite.FindSourceFiles")
                        .cacheDir(cache);
        assertEquals(cache, builder.cacheDir);
    }

    @Test
    @DisplayName("builder stores configFile path")
    void builderStoresConfigFilePath() {
        Path configFile = tempDir.resolve("config.yml");
        RewriteRunner.Builder builder =
                RewriteRunner.builder()
                        .projectDir(tempDir)
                        .activeRecipe("org.openrewrite.FindSourceFiles")
                        .configFile(configFile);
        assertEquals(configFile, builder.configFile);
    }

    @Test
    @DisplayName("builder stores dryRun true")
    void builderStoresDryRunTrue() {
        RewriteRunner.Builder builder =
                RewriteRunner.builder()
                        .projectDir(tempDir)
                        .activeRecipe("org.openrewrite.FindSourceFiles")
                        .dryRun(true);
        assertTrue(builder.dryRun);
    }

    @Test
    @DisplayName("builder stores dryRun false when explicitly set")
    void builderStoresDryRunFalseWhenExplicitlySet() {
        RewriteRunner.Builder builder =
                RewriteRunner.builder()
                        .projectDir(tempDir)
                        .activeRecipe("org.openrewrite.FindSourceFiles")
                        .dryRun(false);
        assertFalse(builder.dryRun);
    }

    @Test
    @DisplayName("builder stores skipPluginRun true")
    void builderStoresSkipPluginRunTrue() {
        RewriteRunner.Builder builder =
                RewriteRunner.builder()
                        .projectDir(tempDir)
                        .activeRecipe("org.openrewrite.FindSourceFiles")
                        .skipPluginRun(true);
        assertTrue(builder.skipPluginRun);
    }

    @Test
    @DisplayName("builder stores timeout overrides")
    void builderStoresTimeoutOverrides() {
        RewriteRunner.Builder builder =
                RewriteRunner.builder()
                        .projectDir(tempDir)
                        .activeRecipe("org.openrewrite.FindSourceFiles")
                        .subprocessRunTimeout(Duration.ofSeconds(45))
                        .pluginRunTimeout(Duration.ofMinutes(15))
                        .artifactResolverConnectTimeout(Duration.ofSeconds(10))
                        .artifactResolverRequestTimeout(Duration.ofSeconds(20));
        assertEquals(Duration.ofSeconds(45), builder.subprocessRunTimeout);
        assertEquals(Duration.ofMinutes(15), builder.pluginRunTimeout);
        assertEquals(Duration.ofSeconds(10), builder.artifactResolverConnectTimeout);
        assertEquals(Duration.ofSeconds(20), builder.artifactResolverRequestTimeout);
    }

    @Test
    @DisplayName("builder stores excludePaths")
    void builderStoresExcludePaths() {
        List<String> paths = List.of("**/generated/**", "**/*.md");
        RewriteRunner.Builder builder =
                RewriteRunner.builder()
                        .projectDir(tempDir)
                        .activeRecipe("org.openrewrite.FindSourceFiles")
                        .excludePaths(paths);
        assertEquals(paths, builder.excludePaths);
    }

    @Test
    @DisplayName("builder stores plainTextMasks")
    void builderStoresPlainTextMasks() {
        List<String> masks = List.of("**/CODEOWNERS", "**/*.txt");
        RewriteRunner.Builder builder =
                RewriteRunner.builder()
                        .projectDir(tempDir)
                        .activeRecipe("org.openrewrite.FindSourceFiles")
                        .plainTextMasks(masks);
        assertEquals(masks, builder.plainTextMasks);
    }

    // ── Default values ───────────────────────────────────────────────────────

    @Test
    @DisplayName("dryRun defaults to false")
    void dryRunDefaultsToFalse() {
        RewriteRunner.Builder builder = RewriteRunner.builder();
        assertFalse(builder.dryRun);
    }

    @Test
    @DisplayName("skipPluginRun defaults to false")
    void skipPluginRunDefaultsToFalse() {
        RewriteRunner.Builder builder = RewriteRunner.builder();
        assertFalse(builder.skipPluginRun);
    }

    @Test
    @DisplayName("timeout overrides default to null")
    void timeoutOverridesDefaultToNull() {
        RewriteRunner.Builder builder = RewriteRunner.builder();
        assertNull(builder.subprocessRunTimeout);
        assertNull(builder.pluginRunTimeout);
        assertNull(builder.artifactResolverConnectTimeout);
        assertNull(builder.artifactResolverRequestTimeout);
    }

    @Test
    @DisplayName("rewriteConfig defaults to null")
    void rewriteConfigDefaultsToNull() {
        RewriteRunner.Builder builder = RewriteRunner.builder();
        assertNull(builder.rewriteConfig);
    }

    @Test
    @DisplayName("cacheDir defaults to null")
    void cacheDirDefaultsToNull() {
        RewriteRunner.Builder builder = RewriteRunner.builder();
        assertNull(builder.cacheDir);
    }

    @Test
    @DisplayName("configFile defaults to null")
    void configFileDefaultsToNull() {
        RewriteRunner.Builder builder = RewriteRunner.builder();
        assertNull(builder.configFile);
    }

    @Test
    @DisplayName("recipeArtifacts defaults to empty")
    void recipeArtifactsDefaultsToEmpty() {
        RewriteRunner.Builder builder = RewriteRunner.builder();
        assertTrue(builder.recipeArtifacts.isEmpty());
    }

    @Test
    @DisplayName("excludePaths defaults to empty")
    void excludePathsDefaultsToEmpty() {
        RewriteRunner.Builder builder = RewriteRunner.builder();
        assertTrue(builder.excludePaths.isEmpty());
    }

    @Test
    @DisplayName("plainTextMasks defaults to empty")
    void plainTextMasksDefaultsToEmpty() {
        RewriteRunner.Builder builder = RewriteRunner.builder();
        assertTrue(builder.plainTextMasks.isEmpty());
    }

    // ── Run-time behaviour ───────────────────────────────────────────────────

    @Test
    @DisplayName("run throws when projectDir does not exist")
    void runThrowsWhenProjectDirDoesNotExist() {
        Path nonExistent = Paths.get("/tmp/surely-does-not-exist-12345xyz");
        RewriteRunner runner =
                RewriteRunner.builder()
                        .projectDir(nonExistent)
                        .activeRecipe("org.openrewrite.FindSourceFiles")
                        .build();
        assertThrows(IllegalArgumentException.class, runner::run);
    }

    @Test
    @DisplayName("auto-discovers rewriterunner.yml from project dir when configFile not set")
    void autoDiscoversRewriterunnerYmlFromProjectDirWhenConfigFileNotSet() throws Exception {
        Path customCache = tempDir.resolve("my-custom-cache");
        Files.writeString(tempDir.resolve("rewriterunner.yml"), "cacheDir: " + customCache);

        RewriteRunner.builder()
                .projectDir(tempDir)
                .activeRecipe("org.openrewrite.FindSourceFiles")
                .dryRun(true)
                .build()
                .run();

        assertTrue(
                customCache.resolve("repository").toFile().exists(),
                "Custom cacheDir from rewriterunner.yml should have been auto-discovered");
    }

    @Test
    @DisplayName("auto-discovers rewriterunner.yml case-insensitively from project dir")
    void autoDiscoversRewriterunnerYmlCaseInsensitivelyFromProjectDir() throws Exception {
        Path customCache = tempDir.resolve("my-custom-cache-ci");
        Files.writeString(tempDir.resolve("RewriteRunner.yml"), "cacheDir: " + customCache);

        RewriteRunner.builder()
                .projectDir(tempDir)
                .activeRecipe("org.openrewrite.FindSourceFiles")
                .dryRun(true)
                .build()
                .run();

        assertTrue(
                customCache.resolve("repository").toFile().exists(),
                "rewriterunner.yml should be found case-insensitively");
    }

    @Test
    @DisplayName("auto-discovers rewrite.yml from project dir when rewrite.yaml absent")
    void autoDiscoversRewriteYmlFromProjectDirWhenRewriteYamlAbsent() throws Exception {
        Files.writeString(
                tempDir.resolve("rewrite.yml"),
                """
                ---
                type: specs.openrewrite.org/v1beta/recipe
                name: io.test.AutoDiscoveredYmlRecipe
                displayName: Auto-discovered yml recipe
                recipeList:
                  - org.openrewrite.FindSourceFiles\
                """);

        RunResult result =
                RewriteRunner.builder()
                        .projectDir(tempDir)
                        .activeRecipe("io.test.AutoDiscoveredYmlRecipe")
                        .cacheDir(tempDir.resolve("cache"))
                        .dryRun(true)
                        .build()
                        .run();

        assertNotNull(result);
    }

    @Test
    @DisplayName("run on empty directory with built-in recipe returns empty results")
    void runOnEmptyDirectoryWithBuiltInRecipeReturnsEmptyResults() {
        RewriteRunner runner =
                RewriteRunner.builder()
                        .projectDir(tempDir)
                        .activeRecipe("org.openrewrite.FindSourceFiles")
                        .cacheDir(tempDir.resolve("cache"))
                        .dryRun(true)
                        .build();
        RunResult result = runner.run();
        assertNotNull(result);
        assertEquals(tempDir, result.projectDir());
        assertFalse(result.hasChanges());
        assertEquals(0, result.changeCount());
        assertTrue(result.changedFiles().isEmpty());
    }

    private static boolean deleteRecursively(Path root) {
        if (!Files.exists(root)) {
            return true;
        }
        boolean[] ok = {true};
        try {
            Files.walkFileTree(
                    root,
                    new SimpleFileVisitor<>() {
                        @Override
                        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                            try {
                                Files.delete(file);
                            } catch (IOException e) {
                                ok[0] = false;
                            }
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFileFailed(Path file, IOException exc) {
                            ok[0] = false;
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult postVisitDirectory(Path dir, IOException exc) {
                            try {
                                Files.delete(dir);
                            } catch (IOException e) {
                                ok[0] = false;
                            }
                            return FileVisitResult.CONTINUE;
                        }
                    });
        } catch (IOException e) {
            return false;
        }
        return ok[0];
    }
}
