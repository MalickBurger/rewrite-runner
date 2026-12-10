package io.github.skhokhlov.rewriterunner.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.ExecutorAttempt;
import io.github.skhokhlov.rewriterunner.ExecutorOutcome;
import io.github.skhokhlov.rewriterunner.ExecutorPhase;
import io.github.skhokhlov.rewriterunner.LogicalExecutor;
import io.github.skhokhlov.rewriterunner.RewriteRunner;
import io.github.skhokhlov.rewriterunner.RunResult;
import io.github.skhokhlov.rewriterunner.UsedExecutionStage;
import io.github.skhokhlov.rewriterunner.lst.SpecializedOwnership;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;

@Tag("integration")
class PluginFirstIntegrationTest extends BaseIntegrationTest {
    private Path projectDir = Path.of("");
    private Path cacheDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("pfit-project-");
        cacheDir = Files.createTempDirectory("pfit-cache-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
        deleteRecursively(cacheDir);
    }

    /** Kotlin's {@code Collection.single()} applied to a map's entries. */
    private static Map.Entry<String, String> singleEntry(Map<String, String> map) {
        if (map.isEmpty()) {
            throw new NoSuchElementException("Collection is empty.");
        }
        if (map.size() > 1) {
            throw new IllegalArgumentException("Collection has more than one element.");
        }
        return map.entrySet().iterator().next();
    }

    /** Kotlin's {@code String.trimEnd('\n')}. */
    private static String trimEndNewlines(String value) {
        int end = value.length();
        while (end > 0 && value.charAt(end - 1) == '\n') {
            end--;
        }
        return value.substring(0, end);
    }

    private static List<ExecutorAttempt> attemptsOf(RunResult result, LogicalExecutor executor) {
        return result.executionDiagnostics().executorAttempts().stream()
                .filter(it -> it.executor() == executor)
                .toList();
    }

    // Installs a fake gradlew whose before/after content is derived from the scenario.
    // Assumes exactly one entry in scenario.expectedAfterFiles (single-file scenarios only).
    private void setupFakeGradlew(PluginScenario scenario) {
        scenario.setUpProject().accept(projectDir);
        Map.Entry<String, String> entry = singleEntry(scenario.expectedAfterFiles());
        String relPath = entry.getKey();
        String afterContent = entry.getValue();
        String beforeContent = readText(projectDir.resolve(relPath));
        writeFakeGradlew(
                projectDir,
                relPath,
                trimEndNewlines(beforeContent),
                trimEndNewlines(afterContent),
                afterContent);
    }

    // Installs a simple fake mvnw (no flag protocol validation) derived from the scenario.
    // Assumes exactly one entry in scenario.expectedAfterFiles (single-file scenarios only).
    private void setupFakeMvnwSimple(PluginScenario scenario) {
        scenario.setUpProject().accept(projectDir);
        Map.Entry<String, String> entry = singleEntry(scenario.expectedAfterFiles());
        String relPath = entry.getKey();
        String afterContent = entry.getValue();
        String beforeContent = readText(projectDir.resolve(relPath));
        writeFakeMvnwSimple(
                projectDir,
                relPath,
                trimEndNewlines(beforeContent),
                trimEndNewlines(afterContent),
                afterContent);
    }

    // Installs the protocol-validating fake mvnw derived from the scenario (see
    // Path.writeFakeMvnwWithProtocolChecks). Assumes exactly one entry in
    // scenario.expectedAfterFiles (single-file scenarios only).
    private void setupFakeMvnwWithProtocolChecks(PluginScenario scenario) {
        scenario.setUpProject().accept(projectDir);
        Map.Entry<String, String> entry = singleEntry(scenario.expectedAfterFiles());
        String relPath = entry.getKey();
        String afterContent = entry.getValue();
        String beforeContent = readText(projectDir.resolve(relPath));
        writeFakeMvnwWithProtocolChecks(
                projectDir,
                relPath,
                trimEndNewlines(beforeContent),
                trimEndNewlines(afterContent),
                afterContent);
    }

    @Test
    @DisplayName("plugin-first Gradle path formats raw diffs and applies changes")
    @DisabledOnOs(OS.WINDOWS)
    void pluginFirstGradlePathFormatsRawDiffsAndAppliesChanges() {
        setupFakeGradlew(PluginScenarios.GRADLE_SINGLE_FILE);

        CliResult result =
                runCli(
                        "--project-dir",
                        projectDir.toString(),
                        "--active-recipe",
                        PluginScenarios.GRADLE_SINGLE_FILE.activeRecipe(),
                        "--cache-dir",
                        cacheDir.toString(),
                        "--output",
                        "files");

        assertEquals(0, result.exitCode());
        assertEquals("src/main/java/App.java", result.stdout().strip());
        assertEquals(
                PluginScenarios.GRADLE_SINGLE_FILE
                        .expectedAfterFiles()
                        .get("src/main/java/App.java"),
                readText(projectDir.resolve("src/main/java/App.java")));
        // Ordering: dry-run must precede apply, and apply must run exactly once.
        assertEquals(
                "rewriteDryRun\nrewriteRun\n", readText(projectDir.resolve("wrapper-calls.log")));
    }

    @Test
    @DisplayName("plugin-first Gradle path populates estimated time saved")
    @DisabledOnOs(OS.WINDOWS)
    void pluginFirstGradlePathPopulatesEstimatedTimeSaved() {
        setupFakeGradlew(PluginScenarios.GRADLE_SINGLE_FILE);

        RunResult result =
                RewriteRunner.builder()
                        .projectDir(projectDir)
                        .activeRecipe(PluginScenarios.GRADLE_SINGLE_FILE.activeRecipe())
                        .cacheDir(cacheDir)
                        .build()
                        .run();

        assertEquals(UsedExecutionStage.PLUGIN, result.executionDiagnostics().stageUsed());
        assertEquals(Duration.ofSeconds(420), result.executionDiagnostics().estimatedTimeSaved());
        List<ExecutorAttempt> pluginAttempts = attemptsOf(result, LogicalExecutor.GRADLE_PLUGIN);
        assertEquals(
                List.of(ExecutorPhase.PLUGIN_DRY_RUN, ExecutorPhase.PLUGIN_APPLY),
                pluginAttempts.stream().map(ExecutorAttempt::phase).toList());
        assertEquals(
                List.of(".", "."),
                pluginAttempts.stream().map(ExecutorAttempt::workingDirectory).toList());
    }

    @Test
    @DisplayName("plugin-first Gradle path falls back when data table estimate is zero")
    @DisabledOnOs(OS.WINDOWS)
    void pluginFirstGradlePathFallsBackWhenDataTableEstimateIsZero() {
        PluginScenario scenario = PluginScenarios.GRADLE_SINGLE_FILE;
        scenario.setUpProject().accept(projectDir);
        Map.Entry<String, String> entry = singleEntry(scenario.expectedAfterFiles());
        String relPath = entry.getKey();
        String afterContent = entry.getValue();
        String beforeContent = readText(projectDir.resolve(relPath));
        writeFakeGradlewWithHeaderOnlyDataTablesAndEstimate(
                projectDir,
                relPath,
                trimEndNewlines(beforeContent),
                trimEndNewlines(afterContent),
                afterContent,
                "7m");

        RunResult result =
                RewriteRunner.builder()
                        .projectDir(projectDir)
                        .activeRecipe(scenario.activeRecipe())
                        .cacheDir(cacheDir)
                        .build()
                        .run();

        assertEquals(UsedExecutionStage.PLUGIN, result.executionDiagnostics().stageUsed());
        assertEquals(Duration.ofMinutes(7), result.executionDiagnostics().estimatedTimeSaved());
    }

    @Test
    @DisplayName("plugin-first Gradle path merges raw plugin diffs with specialized Docker results")
    @DisabledOnOs(OS.WINDOWS)
    void pluginFirstGradlePathMergesRawPluginDiffsWithSpecializedDockerResults() {
        writeText(projectDir.resolve("settings.gradle.kts"), "rootProject.name = \"test\"\n");
        writeText(projectDir.resolve("build.gradle.kts"), "plugins { java }\n");
        projectDir.resolve("src/main/java").toFile().mkdirs();
        Path javaFile = projectDir.resolve("src/main/java/App.java");
        writeText(javaFile, "class App{}\n");
        Path dockerfile = projectDir.resolve("Dockerfile");
        writeText(dockerfile, "FROM ubuntu:PLACEHOLDER\n");
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "22.04");
        writeFakeGradlewWithExclusionChecks(
                projectDir,
                "src/main/java/App.java",
                "class App{}",
                "class App { }",
                "class App { }\n",
                SpecializedOwnership.STAGE0_EXCLUDE_GLOBS);

        RunResult runResult =
                RewriteRunner.builder()
                        .projectDir(projectDir)
                        .activeRecipe("com.example.integration.FindAndReplace")
                        .cacheDir(cacheDir)
                        .build()
                        .run();

        assertEquals(
                UsedExecutionStage.PLUGIN,
                runResult.executionDiagnostics().stageUsed(),
                "runResult=" + runResult);
        Integer parsedFileCount = runResult.executionDiagnostics().parsedFileCount();
        assertTrue((parsedFileCount != null ? parsedFileCount : 0) > 0);
        assertEquals(
                Set.of(Path.of("src/main/java/App.java"), Path.of("Dockerfile")),
                runResult.rawDiffs().keySet());
        assertTrue(runResult.results().isEmpty());
        assertEquals("class App { }\n", readText(javaFile));
        assertEquals("FROM ubuntu:22.04\n", readText(dockerfile));
        assertEquals(Set.of(javaFile, dockerfile), new LinkedHashSet<>(runResult.changedFiles()));
        assertEquals(
                "rewriteDryRun\nrewriteRun\n", readText(projectDir.resolve("wrapper-calls.log")));
    }

    // #268: the plugin logs an unresolvable recipeList entry at ERROR, runs only the entries
    // it could resolve, and exits 0 with real patches. Stage 0 must not claim that as a win —
    // the LST stage resolves recipes from an independent classpath and may run the whole
    // recipe, so the run has to fall through to it.
    @Test
    @DisplayName("an unresolved sub-recipe reported by the plugin falls through to the LST stage")
    @DisabledOnOs(OS.WINDOWS)
    void anUnresolvedSubRecipeReportedByThePluginFallsThroughToTheLstStage() {
        PluginScenario scenario = PluginScenarios.GRADLE_SINGLE_FILE;
        scenario.setUpProject().accept(projectDir);
        Map.Entry<String, String> entry = singleEntry(scenario.expectedAfterFiles());
        String relPath = entry.getKey();
        String afterContent = entry.getValue();
        String beforeContent = readText(projectDir.resolve(relPath));
        writeFakeGradlewWithUnresolvedSubRecipe(
                projectDir,
                relPath,
                trimEndNewlines(beforeContent),
                trimEndNewlines(afterContent),
                afterContent);

        RunResult runResult =
                RewriteRunner.builder()
                        .projectDir(projectDir)
                        .activeRecipe(scenario.activeRecipe())
                        .cacheDir(cacheDir)
                        .build()
                        .run();

        assertNotEquals(
                UsedExecutionStage.PLUGIN,
                runResult.executionDiagnostics().stageUsed(),
                "runResult=" + runResult);
        // rewriteRun must never have been reached: a partially initialized recipe must not
        // write a partial migration to disk before the fallback gets its turn.
        assertEquals("rewriteDryRun\n", readText(projectDir.resolve("wrapper-calls.log")));
        // The LST stage resolves com.example.integration.FindAndReplace from rewrite.yaml and
        // completes the change the plugin never applied. Containment, not an exact key set:
        // unlike Stage 0 the fallback parses the whole tree, so this FindAndReplace also
        // rewrites its own `find:` literal inside rewrite.yaml and the fake wrapper script.
        assertEquals(afterContent, readText(projectDir.resolve(relPath)));
        assertTrue(
                runResult.rawDiffs().containsKey(Path.of(relPath)),
                "rawDiffs=" + runResult.rawDiffs().keySet());
        // The reason has to survive into diagnostics, naming the recipe that did not resolve.
        List<ExecutorAttempt> gradleAttempts = attemptsOf(runResult, LogicalExecutor.GRADLE_PLUGIN);
        if (gradleAttempts.isEmpty()) {
            throw new NoSuchElementException(
                    "Collection contains no element matching the predicate.");
        }
        if (gradleAttempts.size() > 1) {
            throw new IllegalArgumentException(
                    "Collection contains more than one matching element.");
        }
        ExecutorAttempt dryRunAttempt = gradleAttempts.get(0);
        assertEquals(ExecutorPhase.PLUGIN_DRY_RUN, dryRunAttempt.phase());
        assertEquals(ExecutorOutcome.FAILED, dryRunAttempt.outcome());
        String message = dryRunAttempt.message();
        assertTrue(
                (message != null ? message : "").contains(MISSING_SUB_RECIPE),
                "message=" + dryRunAttempt.message());
    }

    @Test
    @DisplayName(
            "an excluded specialized file does not start a specialized worker after plugin success")
    @DisabledOnOs(OS.WINDOWS)
    void anExcludedSpecializedFileDoesNotStartASpecializedWorkerAfterPluginSuccess() {
        setupFakeGradlew(PluginScenarios.GRADLE_SINGLE_FILE);
        writeText(projectDir.resolve("Dockerfile"), "FROM ubuntu:PLACEHOLDER\n");

        RunResult result =
                RewriteRunner.builder()
                        .projectDir(projectDir)
                        .activeRecipe(PluginScenarios.GRADLE_SINGLE_FILE.activeRecipe())
                        .cacheDir(cacheDir)
                        .excludePaths(List.of("Dockerfile"))
                        .build()
                        .run();

        assertEquals(UsedExecutionStage.PLUGIN, result.executionDiagnostics().stageUsed());
        assertFalse(
                result.executionDiagnostics().executorAttempts().stream()
                        .anyMatch(it -> it.executor() == LogicalExecutor.LST_WORKER));
    }

    @Test
    @DisplayName("specialized pass recipe-load failure does not fail a successful plugin run")
    @DisabledOnOs(OS.WINDOWS)
    void specializedPassRecipeLoadFailureDoesNotFailASuccessfulPluginRun() {
        // Stage 0 succeeds (the fake plugin patches the Java file) and the project
        // contains an owned Dockerfile, but the active recipe is known ONLY to the
        // project's own build — there is no rewrite.yaml and no recipe artifact, so the
        // in-process specialized pass cannot resolve it. The pass must degrade to
        // plugin-only results rather than throwing and failing an already-successful run.
        writeText(projectDir.resolve("settings.gradle.kts"), "rootProject.name = \"test\"\n");
        writeText(projectDir.resolve("build.gradle.kts"), "plugins { java }\n");
        projectDir.resolve("src/main/java").toFile().mkdirs();
        Path javaFile = projectDir.resolve("src/main/java/App.java");
        writeText(javaFile, "class App{}\n");
        Path dockerfile = projectDir.resolve("Dockerfile");
        writeText(dockerfile, "FROM ubuntu:PLACEHOLDER\n");
        writeFakeGradlew(
                projectDir,
                "src/main/java/App.java",
                "class App{}",
                "class App { }",
                "class App { }\n");

        RunResult runResult =
                RewriteRunner.builder()
                        .projectDir(projectDir)
                        .activeRecipe("com.example.only.known.to.plugin.Recipe")
                        .cacheDir(cacheDir)
                        .build()
                        .run();

        assertEquals(
                UsedExecutionStage.PLUGIN,
                runResult.executionDiagnostics().stageUsed(),
                "runResult=" + runResult);
        assertEquals(Set.of(Path.of("src/main/java/App.java")), runResult.rawDiffs().keySet());
        assertTrue(runResult.results().isEmpty());
        // Dockerfile untouched because the specialized recipe never ran.
        assertEquals("FROM ubuntu:PLACEHOLDER\n", readText(dockerfile));
        assertEquals("class App { }\n", readText(javaFile));
    }

    @Test
    @DisplayName("plugin-first Maven path with no owned files keeps plugin-only diagnostics")
    @DisabledOnOs(OS.WINDOWS)
    void pluginFirstMavenPathWithNoOwnedFilesKeepsPluginOnlyDiagnostics() {
        writeText(
                projectDir.resolve("pom.xml"),
                """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.example</groupId>
                  <artifactId>test</artifactId>
                  <version>1.0-SNAPSHOT</version>
                </project>\
                """);
        projectDir.resolve("src/main/java").toFile().mkdirs();
        Path javaFile = projectDir.resolve("src/main/java/App.java");
        writeText(javaFile, "class App{}\n");
        writeFakeMvnwWithExclusionChecks(
                projectDir,
                "src/main/java/App.java",
                "class App{}",
                "class App { }",
                "class App { }\n",
                SpecializedOwnership.STAGE0_EXCLUDE_GLOBS);

        RunResult runResult =
                RewriteRunner.builder()
                        .projectDir(projectDir)
                        .activeRecipe("com.example.integration.FindAndReplace")
                        .cacheDir(cacheDir)
                        .build()
                        .run();

        assertEquals(
                UsedExecutionStage.PLUGIN,
                runResult.executionDiagnostics().stageUsed(),
                "runResult=" + runResult);
        assertEquals(null, runResult.executionDiagnostics().parsedFileCount());
        assertTrue(runResult.results().isEmpty());
        assertEquals(Set.of(Path.of("src/main/java/App.java")), runResult.rawDiffs().keySet());
        assertEquals("class App { }\n", readText(javaFile));
        assertEquals(List.of(javaFile), runResult.changedFiles());
        assertEquals("dryRun\nrun\n", readText(projectDir.resolve("wrapper-calls.log")));
    }

    @Test
    @DisplayName("plugin-first runs in an orphan subdir unit when the root has no build file")
    @DisabledOnOs(OS.WINDOWS)
    void pluginFirstRunsInAnOrphanSubdirUnitWhenTheRootHasNoBuildFile() {
        // Root-less monorepo: no build file at the root, one Gradle build unit in svc-a/,
        // and a shared root gradlew wrapper (the unit carries none, so the root wrapper
        // is used). Stage 0 must discover svc-a, run the plugin there, and rebase the diff
        // to svc-a/ at the repository root.
        Path unit = projectDir.resolve("svc-a");
        unit.resolve("src/main/java").toFile().mkdirs();
        writeText(unit.resolve("build.gradle.kts"), "plugins { java }\n");
        Path javaFile = unit.resolve("src/main/java/App.java");
        writeText(javaFile, "class App{}\n");
        writeFakeGradlew(
                projectDir,
                "src/main/java/App.java",
                "class App{}",
                "class App { }",
                "class App { }\n");

        RunResult runResult =
                RewriteRunner.builder()
                        .projectDir(projectDir)
                        .activeRecipe("com.example.integration.FindAndReplace")
                        .cacheDir(cacheDir)
                        .build()
                        .run();

        assertEquals(
                UsedExecutionStage.PLUGIN,
                runResult.executionDiagnostics().stageUsed(),
                "runResult=" + runResult);
        assertEquals(
                Set.of(Path.of("svc-a/src/main/java/App.java")), runResult.rawDiffs().keySet());
        assertEquals("class App { }\n", readText(javaFile));
        assertEquals(List.of(javaFile), runResult.changedFiles());
        assertEquals(
                "rewriteDryRun\nrewriteRun\n", readText(projectDir.resolve("wrapper-calls.log")));
        List<ExecutorAttempt> pluginAttempts = attemptsOf(runResult, LogicalExecutor.GRADLE_PLUGIN);
        assertEquals(
                List.of(ExecutorPhase.PLUGIN_DRY_RUN, ExecutorPhase.PLUGIN_APPLY),
                pluginAttempts.stream().map(ExecutorAttempt::phase).toList());
        assertEquals(
                List.of("svc-a", "svc-a"),
                pluginAttempts.stream().map(ExecutorAttempt::workingDirectory).toList());
    }

    @Test
    @DisplayName("plugin diagnostics preserve the Gradle failure and actual Maven fallback")
    @DisabledOnOs(OS.WINDOWS)
    void pluginDiagnosticsPreserveTheGradleFailureAndActualMavenFallback() {
        setupFakeMvnwSimple(PluginScenarios.MAVEN_SINGLE_FILE);
        writeText(projectDir.resolve("build.gradle.kts"), "plugins { java }\n");
        writeFakeExitOneWrapper(projectDir, "gradlew");

        RunResult result =
                RewriteRunner.builder()
                        .projectDir(projectDir)
                        .activeRecipe(PluginScenarios.MAVEN_SINGLE_FILE.activeRecipe())
                        .cacheDir(cacheDir)
                        .build()
                        .run();

        List<ExecutorAttempt> pluginAttempts =
                result.executionDiagnostics().executorAttempts().stream()
                        .filter(it ->
                                it.executor() == LogicalExecutor.GRADLE_PLUGIN
                                        || it.executor() == LogicalExecutor.MAVEN_PLUGIN)
                        .toList();
        assertEquals(
                List.of(
                        LogicalExecutor.GRADLE_PLUGIN,
                        LogicalExecutor.MAVEN_PLUGIN,
                        LogicalExecutor.MAVEN_PLUGIN),
                pluginAttempts.stream().map(ExecutorAttempt::executor).toList());
        assertEquals(
                List.of(
                        ExecutorPhase.PLUGIN_DRY_RUN,
                        ExecutorPhase.PLUGIN_DRY_RUN,
                        ExecutorPhase.PLUGIN_APPLY),
                pluginAttempts.stream().map(ExecutorAttempt::phase).toList());
        assertEquals(
                List.of(".", ".", "."),
                pluginAttempts.stream().map(ExecutorAttempt::workingDirectory).toList());
        if (pluginAttempts.isEmpty()) {
            throw new NoSuchElementException("List is empty.");
        }
        assertEquals(ExecutorOutcome.FAILED, pluginAttempts.get(0).outcome());
        assertEquals(UsedExecutionStage.PLUGIN, result.executionDiagnostics().stageUsed());
    }

    // This test specifically tests CLI bypass behavior, not recipe execution.
    // It intentionally sets up a project WITHOUT a rewrite.yaml so the LST pipeline
    // cannot find `com.example.Recipe`, producing a non-zero exit code.
    @Test
    @DisplayName("--skip-plugin-run bypasses fake plugin path")
    @DisabledOnOs(OS.WINDOWS)
    void skipPluginRunBypassesFakePluginPath() {
        writeText(projectDir.resolve("build.gradle.kts"), "");
        projectDir.resolve("src").toFile().mkdirs();
        writeText(projectDir.resolve("src/App.java"), "class App{}\n");
        writeFakeGradlew(
                projectDir, "src/App.java", "class App{}", "class App { }", "class App { }\n");

        CliResult result =
                runCli(
                        "--project-dir",
                        projectDir.toString(),
                        "--active-recipe",
                        "com.example.Recipe",
                        "--cache-dir",
                        cacheDir.toString(),
                        "--skip-plugin-run");

        assertTrue(result.exitCode() != 0);
        assertEquals("class App{}\n", readText(projectDir.resolve("src/App.java")));
    }

    @Test
    @DisplayName(
            "plugin-first Maven path applies patch via reportOutputDirectory and mutates source")
    @DisabledOnOs(OS.WINDOWS)
    void pluginFirstMavenPathAppliesPatchViaReportOutputDirectoryAndMutatesSource() {
        setupFakeMvnwSimple(PluginScenarios.MAVEN_SINGLE_FILE);

        CliResult result =
                runCli(
                        "--project-dir",
                        projectDir.toString(),
                        "--active-recipe",
                        PluginScenarios.MAVEN_SINGLE_FILE.activeRecipe(),
                        "--cache-dir",
                        cacheDir.toString(),
                        "--output",
                        "files");

        assertEquals(
                0, result.exitCode(), "stderr=" + result.stderr() + "\nstdout=" + result.stdout());
        assertEquals("src/main/java/App.java", result.stdout().strip());
        assertEquals(
                PluginScenarios.MAVEN_SINGLE_FILE
                        .expectedAfterFiles()
                        .get("src/main/java/App.java"),
                readText(projectDir.resolve("src/main/java/App.java")));
        // Order: dryRun discovers the patch, then run applies it. Exactly one of each.
        assertEquals("dryRun\nrun\n", readText(projectDir.resolve("wrapper-calls.log")));
    }

    @Test
    @DisplayName("plugin-first Maven path populates estimated time saved")
    @DisabledOnOs(OS.WINDOWS)
    void pluginFirstMavenPathPopulatesEstimatedTimeSaved() {
        setupFakeMvnwSimple(PluginScenarios.MAVEN_SINGLE_FILE);

        RunResult result =
                RewriteRunner.builder()
                        .projectDir(projectDir)
                        .activeRecipe(PluginScenarios.MAVEN_SINGLE_FILE.activeRecipe())
                        .cacheDir(cacheDir)
                        .build()
                        .run();

        assertEquals(UsedExecutionStage.PLUGIN, result.executionDiagnostics().stageUsed());
        assertEquals(Duration.ofSeconds(420), result.executionDiagnostics().estimatedTimeSaved());
    }

    @Test
    @DisplayName("plugin-first Maven path falls back when data table estimates are zero")
    @DisabledOnOs(OS.WINDOWS)
    void pluginFirstMavenPathFallsBackWhenDataTableEstimatesAreZero() {
        PluginScenario scenario = PluginScenarios.MAVEN_SINGLE_FILE;
        scenario.setUpProject().accept(projectDir);
        Map.Entry<String, String> entry = singleEntry(scenario.expectedAfterFiles());
        String relPath = entry.getKey();
        String afterContent = entry.getValue();
        String beforeContent = readText(projectDir.resolve(relPath));
        writeFakeMvnwWithHeaderOnlyDataTablesAndEstimate(
                projectDir,
                relPath,
                trimEndNewlines(beforeContent),
                trimEndNewlines(afterContent),
                afterContent,
                "9m");

        RunResult result =
                RewriteRunner.builder()
                        .projectDir(projectDir)
                        .activeRecipe(scenario.activeRecipe())
                        .cacheDir(cacheDir)
                        .build()
                        .run();

        assertEquals(UsedExecutionStage.PLUGIN, result.executionDiagnostics().stageUsed());
        assertEquals(Duration.ofMinutes(9), result.executionDiagnostics().estimatedTimeSaved());
    }

    @Test
    @DisplayName("plugin-first Maven dry-run produces diff without invoking rewrite:run")
    @DisabledOnOs(OS.WINDOWS)
    void pluginFirstMavenDryRunProducesDiffWithoutInvokingRewriteRun() {
        setupFakeMvnwSimple(PluginScenarios.MAVEN_SINGLE_FILE);

        CliResult result =
                runCli(
                        "--project-dir",
                        projectDir.toString(),
                        "--active-recipe",
                        PluginScenarios.MAVEN_SINGLE_FILE.activeRecipe(),
                        "--cache-dir",
                        cacheDir.toString(),
                        "--dry-run",
                        "--output",
                        "diff");

        assertEquals(
                0, result.exitCode(), "stderr=" + result.stderr() + "\nstdout=" + result.stdout());
        // Source must be untouched on dry-run.
        assertEquals("class App{}\n", readText(projectDir.resolve("src/main/java/App.java")));
        assertTrue(
                result.stdout().contains("-class App{}")
                        && result.stdout().contains("+class App { }"),
                "expected dry-run diff in stdout, got:\n" + result.stdout());
        // rewrite:run must not be invoked under --dry-run.
        assertEquals("dryRun\n", readText(projectDir.resolve("wrapper-calls.log")));
    }

    // Validates that MavenPluginStrategy sends the correct flag format to the Maven wrapper:
    // - unprefixed `-DreportOutputDirectory=` (not `-Drewrite.reportOutputDirectory=`)
    // - `-Drewrite.runPerSubmodule=false`
    // - `-Drewrite.exportDatatables=true`
    // A regression to the wrong flag format causes the fake wrapper to exit 2 here.
    @Test
    @DisplayName(
            "maven fake-wrapper flag protocol: report directory, runPerSubmodule, and datatables")
    @DisabledOnOs(OS.WINDOWS)
    void mavenFakeWrapperFlagProtocolReportDirectoryRunPerSubmoduleAndDatatables() {
        setupFakeMvnwWithProtocolChecks(PluginScenarios.MAVEN_SINGLE_FILE);

        CliResult result =
                runCli(
                        "--project-dir",
                        projectDir.toString(),
                        "--active-recipe",
                        PluginScenarios.MAVEN_SINGLE_FILE.activeRecipe(),
                        "--cache-dir",
                        cacheDir.toString(),
                        "--output",
                        "files");

        assertEquals(
                0, result.exitCode(), "stderr=" + result.stderr() + "\nstdout=" + result.stdout());
        assertEquals("src/main/java/App.java", result.stdout().strip());
        // Ordering: dryRun must precede run, and run must run exactly once.
        assertEquals("dryRun\nrun\n", readText(projectDir.resolve("wrapper-calls.log")));
    }
}
