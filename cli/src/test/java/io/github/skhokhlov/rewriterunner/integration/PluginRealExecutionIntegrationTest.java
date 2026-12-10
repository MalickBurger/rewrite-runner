package io.github.skhokhlov.rewriterunner.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.RewriteRunner;
import io.github.skhokhlov.rewriterunner.RunResult;
import io.github.skhokhlov.rewriterunner.Unchecked;
import io.github.skhokhlov.rewriterunner.UsedExecutionStage;
import io.github.skhokhlov.rewriterunner.config.RepositoryConfig;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.regex.Pattern;

/**
 * Stage 0 integration tests that exercise the REAL OpenRewrite Gradle/Maven plugins.
 *
 * <p>Selected by the {@code real-plugin} class tag ({@code ./gradlew :cli:testRealPlugin});
 * excluded from the default untagged test lane.
 *
 * <p>Each scenario:
 *
 * <ol>
 *   <li>Lays out a project on disk via {@link PluginScenario#setUpProject}.
 *   <li>Installs a thin wrapper shim that exec's the real Maven/Gradle distribution from {@link
 *       ToolchainCache} (downloaded once, cached in {@code cli/build/test-cache/toolchains/}).
 *   <li>Invokes {@link RewriteRunner} directly (not the CLI) so we can assert on {@link
 *       RunResult#executionDiagnostics} — specifically that {@link UsedExecutionStage#PLUGIN}
 *       produced the change. This is the strong signal that Stage 0 actually ran; without it, an
 *       LST-fallback success would pass the file-content assertions and silently mask Stage 0
 *       regressions.
 * </ol>
 *
 * <p>The Linux CI lane treats Maven Central and wrapper toolchains as required prerequisites. The
 * POSIX wrapper fixture is not selected on Windows.
 */
// NOTE(java-port): the Kotlin spec registered several tests from `forEach` loops over scenarios,
// selectors, tools and monorepo layouts. Each generated test is an explicit @Test method here,
// with its display name spelled out exactly as the Kotlin template produced it, and the loop body
// moved to a private helper.
@Tag("real-plugin")
class PluginRealExecutionIntegrationTest extends BaseIntegrationTest {

    // ─── Happy path per scenario ──────────────────────────────────────────────

    @Test
    @DisplayName("real plugin: Gradle single-file FindAndReplace — happy path")
    @DisabledOnOs(OS.WINDOWS)
    void realPluginGradleSingleFileFindAndReplaceHappyPath() throws Exception {
        runRealPluginScenario(PluginScenarios.GRADLE_SINGLE_FILE, false);
    }

    @Test
    @DisplayName("real plugin: Maven single-file FindAndReplace — happy path")
    @DisabledOnOs(OS.WINDOWS)
    void realPluginMavenSingleFileFindAndReplaceHappyPath() throws Exception {
        runRealPluginScenario(PluginScenarios.MAVEN_SINGLE_FILE, false);
    }

    @Test
    @DisplayName("real plugin: Maven multi-module FindAndReplace — happy path")
    @DisabledOnOs(OS.WINDOWS)
    void realPluginMavenMultiModuleFindAndReplaceHappyPath() throws Exception {
        runRealPluginScenario(PluginScenarios.MAVEN_MULTI_MODULE, false);
    }

    @Test
    @DisplayName("real plugin: Gradle multi-project FindAndReplace — happy path")
    @DisabledOnOs(OS.WINDOWS)
    void realPluginGradleMultiProjectFindAndReplaceHappyPath() throws Exception {
        runRealPluginScenario(PluginScenarios.GRADLE_MULTI_PROJECT, false);
    }

    // ─── Missing sub-recipe per scenario ──────────────────────────────────────

    @Test
    @DisplayName(
            "real plugin: Gradle single-file FindAndReplace rejects a missing sub-recipe before"
                    + " apply")
    @DisabledOnOs(OS.WINDOWS)
    void realPluginGradleSingleFileFindAndReplaceRejectsAMissingSubRecipeBeforeApply()
            throws Exception {
        runMissingSubRecipeScenario(PluginScenarios.GRADLE_SINGLE_FILE);
    }

    @Test
    @DisplayName(
            "real plugin: Maven single-file FindAndReplace rejects a missing sub-recipe before"
                    + " apply")
    @DisabledOnOs(OS.WINDOWS)
    void realPluginMavenSingleFileFindAndReplaceRejectsAMissingSubRecipeBeforeApply()
            throws Exception {
        runMissingSubRecipeScenario(PluginScenarios.MAVEN_SINGLE_FILE);
    }

    private static void runMissingSubRecipeScenario(PluginScenario scenario) throws Exception {
        requireMavenCentralReachable();
        Path projectDir = Files.createTempDirectory("real-plugin-unresolved-");
        Path cacheDir = Files.createTempDirectory("real-plugin-unresolved-cache-");
        try {
            scenario.setUpProject().accept(projectDir);
            Path source = projectDir.resolve("src/main/java/App.java");
            String original = readText(source);
            Path yaml = projectDir.resolve("rewrite.yaml");
            writeText(yaml, readText(yaml) + "\n  - com.example.MissingSubRecipe\n");
            installRealWrapper(projectDir);
            boolean isMaven = Files.exists(projectDir.resolve("pom.xml"));
            Path wrapper = projectDir.resolve(isMaven ? "mvnw" : "gradlew");
            // Keep the real tool and output, recording its exit status and goals so
            // infrastructure failures cannot masquerade as marker detection. Copy Maven
            // output before the strategy cleans up its private report directory.
            writeText(
                    wrapper,
                    readText(wrapper).replace("exec ", "")
                            + """
                            status=$?
                            for arg in "$@"; do
                              case "${arg}" in
                                -DreportOutputDirectory=*)
                                  report_dir="${arg#-DreportOutputDirectory=}"
                                  cp "${report_dir}/rewrite.patch" observed-rewrite.patch
                                  ;;
                              esac
                            done
                            printf '%s|%s\\n' "$*" "${status}" >> wrapper-calls.log
                            exit ${status}
                            """);

            IllegalStateException failure =
                    assertThrows(
                            IllegalStateException.class,
                            () ->
                                    RewriteRunner.builder()
                                            .projectDir(projectDir)
                                            .activeRecipe(scenario.activeRecipe())
                                            .rewriteConfig(yaml)
                                            .cacheDir(cacheDir)
                                            .build()
                                            .run());
            // The independent LST loader also cannot resolve this fixture's recipe.
            assertTrue(
                    Objects.toString(failure.getMessage(), "")
                            .contains("com.example.MissingSubRecipe"));
            List<String> calls =
                    Arrays.asList(
                            readText(projectDir.resolve("wrapper-calls.log"))
                                    .split("\r\n|\n|\r", -1));
            String dryRun =
                    single(calls, it -> it.contains("dryRun") || it.contains("rewriteDryRun"));
            assertTrue(dryRun.endsWith("|0"), dryRun);
            assertTrue(
                    calls.stream()
                            .noneMatch(it -> it.contains("rewriteRun") || it.contains(":run ")));
            Path patch =
                    projectDir.resolve(
                            isMaven
                                    ? "observed-rewrite.patch"
                                    : "build/reports/rewrite/rewrite.patch");
            assertTrue(readText(patch).contains("+class App { }"));
            assertEquals(original, readText(source));
        } finally {
            deleteRecursively(projectDir);
            deleteRecursively(cacheDir);
        }
    }

    @Test
    @DisplayName(
            "real plugin: Maven resolves authenticated recipes snapshots plugins and dependencies"
                    + " with existing settings")
    @DisabledOnOs(OS.WINDOWS)
    void
            realPluginMavenResolvesAuthenticatedRecipesSnapshotsPluginsAndDependenciesWithExistingSettings() {
        MavenRepositoryScenario.runMavenRepositoryScenario();
    }

    @Test
    @DisplayName("real plugin: Maven dry-run does not mutate sources")
    @DisabledOnOs(OS.WINDOWS)
    void realPluginMavenDryRunDoesNotMutateSources() throws Exception {
        runRealPluginScenario(PluginScenarios.MAVEN_SINGLE_FILE, true);
    }

    // ─── Recipe artifact selectors ────────────────────────────────────────────

    @Test
    @DisplayName("real plugin: Gradle resolves LATEST recipe artifact")
    @DisabledOnOs(OS.WINDOWS)
    void realPluginGradleResolvesLatestRecipeArtifact() throws Exception {
        runRecipeArtifactSelectorScenario("LATEST");
    }

    @Test
    @DisplayName("real plugin: Gradle resolves versionless recipe artifact")
    @DisabledOnOs(OS.WINDOWS)
    void realPluginGradleResolvesVersionlessRecipeArtifact() throws Exception {
        runRecipeArtifactSelectorScenario("versionless");
    }

    private static void runRecipeArtifactSelectorScenario(String selector) throws Exception {
        requireMavenCentralReachable();
        Path repository = Files.createTempDirectory("real-plugin-latest-repository-");
        Path projectDir = Files.createTempDirectory("real-plugin-latest-project-");
        Path cacheDir = Files.createTempDirectory("real-plugin-latest-cache-");
        try {
            String published = publishExecutorProbeArtifact(repository);
            int lastColon = published.lastIndexOf(':');
            String module = lastColon < 0 ? published : published.substring(0, lastColon);
            String coordinate = selector.equals("LATEST") ? module + ":LATEST" : module;
            Path probeOutput = projectDir.resolve("executor-probe.csv");
            setUpProbeProject(projectDir, ProbeBuildTool.GRADLE, repository, probeOutput);
            installRealWrapper(projectDir);
            RunResult result =
                    RewriteRunner.builder()
                            .projectDir(projectDir)
                            .activeRecipe("com.example.ExecutorProbe")
                            .recipeArtifact(coordinate)
                            .artifactRepository(new RepositoryConfig(repository.toUri().toString()))
                            .cacheDir(cacheDir)
                            .rewriteConfig(projectDir.resolve("rewrite.yaml"))
                            .build()
                            .run();

            assertEquals(UsedExecutionStage.PLUGIN, result.executionDiagnostics().stageUsed());
            assertTrue(!readProbeRows(probeOutput).isEmpty());
        } finally {
            deleteRecursively(projectDir);
            deleteRecursively(cacheDir);
            deleteRecursively(repository);
        }
    }

    @Test
    @DisplayName("real plugin: Gradle and Maven recipe JVMs observe configured executor heap")
    @DisabledOnOs(OS.WINDOWS)
    void realPluginGradleAndMavenRecipeJvmsObserveConfiguredExecutorHeap() throws Exception {
        requireMavenCentralReachable();
        Path repository = Files.createTempDirectory("real-plugin-probe-repository-");
        try {
            String coordinate = publishExecutorProbeArtifact(repository);
            for (ProbeBuildTool tool : ProbeBuildTool.values()) {
                Path projectDir =
                        Files.createTempDirectory("real-plugin-probe-" + tool.name() + "-");
                Path cacheDir = Files.createTempDirectory("real-plugin-probe-cache-");
                Path probeOutput = projectDir.resolve("executor-probe.csv");
                try {
                    setUpProbeProject(projectDir, tool, repository, probeOutput);
                    installRealWrapper(projectDir);

                    RunResult result =
                            RewriteRunner.builder()
                                    .projectDir(projectDir)
                                    .activeRecipe("com.example.ExecutorProbe")
                                    .recipeArtifact(coordinate)
                                    .artifactRepository(
                                            new RepositoryConfig(repository.toUri().toString()))
                                    .cacheDir(cacheDir)
                                    .executorJvmArgs(List.of("-Xmx512m"))
                                    .rewriteConfig(projectDir.resolve("rewrite.yaml"))
                                    .build()
                                    .run();

                    assertEquals(
                            UsedExecutionStage.PLUGIN, result.executionDiagnostics().stageUsed());
                    List<ExecutorProbeRow> rows = readProbeRows(probeOutput);
                    assertTrue(!rows.isEmpty(), tool.name() + " plugin did not write probe output");
                    for (ExecutorProbeRow row : rows) {
                        assertTrue(
                                row.processId() != ProcessHandle.current().pid(),
                                "Probe ran in the coordinator instead of the "
                                        + tool.name()
                                        + " plugin JVM");
                        assertEquals(512L * 1024L * 1024L, row.maximumHeapBytes());
                        assertTrue(
                                row.inputArguments().contains("-Xmx512m"),
                                tool.name()
                                        + " recipe JVM did not receive configured heap: "
                                        + row.inputArguments());
                    }
                } finally {
                    deleteRecursively(projectDir);
                    deleteRecursively(cacheDir);
                }
            }
        } finally {
            deleteRecursively(repository);
        }
    }

    // ─── Multi-module exclusions ──────────────────────────────────────────────

    @Test
    @DisplayName("real plugin: Gradle root exclusion reaches subproject files")
    @DisabledOnOs(OS.WINDOWS)
    void realPluginGradleRootExclusionReachesSubprojectFiles() throws Exception {
        runMultiModuleExclusionScenario(
                MultiModuleBuildTool.GRADLE,
                List.of("**/Skip.java"),
                Set.of(ROOT_SOURCE, LIB_KEEP_SOURCE),
                Set.of(LIB_SKIP_SOURCE));
    }

    @Test
    @DisplayName("real plugin: Maven root exclusion reaches subproject files")
    @DisabledOnOs(OS.WINDOWS)
    void realPluginMavenRootExclusionReachesSubprojectFiles() throws Exception {
        runMultiModuleExclusionScenario(
                MultiModuleBuildTool.MAVEN,
                List.of("**/Skip.java"),
                Set.of(ROOT_SOURCE, LIB_KEEP_SOURCE),
                Set.of(LIB_SKIP_SOURCE));
    }

    @Test
    @DisplayName("real plugin: Gradle module-relative exclusion does not reach subproject file")
    @DisabledOnOs(OS.WINDOWS)
    void realPluginGradleModuleRelativeExclusionDoesNotReachSubprojectFile() throws Exception {
        runMultiModuleExclusionScenario(
                MultiModuleBuildTool.GRADLE,
                List.of("src/main/java/com/example/Skip.java"),
                Set.of(ROOT_SOURCE, LIB_KEEP_SOURCE, LIB_SKIP_SOURCE),
                Set.of());
    }

    @Test
    @DisplayName("real plugin: Maven module-relative exclusion does not reach submodule file")
    @DisabledOnOs(OS.WINDOWS)
    void realPluginMavenModuleRelativeExclusionDoesNotReachSubmoduleFile() throws Exception {
        runMultiModuleExclusionScenario(
                MultiModuleBuildTool.MAVEN,
                List.of("src/main/java/com/example/Skip.java"),
                Set.of(ROOT_SOURCE, LIB_KEEP_SOURCE, LIB_SKIP_SOURCE),
                Set.of());
    }

    @Test
    @DisplayName("real plugin: orphan Gradle subdir unit runs Stage 0 and rebases the diff")
    @DisabledOnOs(OS.WINDOWS)
    void realPluginOrphanGradleSubdirUnitRunsStage0AndRebasesTheDiff() throws Exception {
        requireMavenCentralReachable();
        Path projectDir = Files.createTempDirectory("real-plugin-orphan-");
        Path cacheDir = Files.createTempDirectory("real-plugin-orphan-cache-");
        try {
            // Root-less monorepo: no build descriptor at the root, one self-contained Gradle
            // unit in svc-a/. Stage 0 must discover svc-a, run the real plugin there, and
            // rebase the diff to svc-a/ at the repository root.
            Path unit = projectDir.resolve("svc-a");
            unit.resolve("src/main/java").toFile().mkdirs();
            writeText(unit.resolve("settings.gradle.kts"), "rootProject.name = \"svc-a\"\n");
            writeText(unit.resolve("build.gradle.kts"), "plugins { java }\n");
            writeText(unit.resolve("src/main/java/App.java"), "class App{}\n");
            writeFindAndReplaceRecipe(projectDir, "class App{}", "class App { }");
            Path gradleBin = ToolchainCache.gradleHome().resolve("bin/gradle").toAbsolutePath();
            Path gradlew = unit.resolve("gradlew");
            writeText(gradlew, "#!/bin/sh\nexec \"" + gradleBin + "\" \"$@\"\n");
            Files.setPosixFilePermissions(gradlew, POSIX_EXECUTABLE);

            RunResult result =
                    RewriteRunner.builder()
                            .projectDir(projectDir)
                            .activeRecipe("com.example.integration.FindAndReplace")
                            .cacheDir(cacheDir)
                            .rewriteConfig(projectDir.resolve("rewrite.yaml"))
                            .build()
                            .run();

            assertEquals(
                    UsedExecutionStage.PLUGIN,
                    result.executionDiagnostics().stageUsed(),
                    "Expected Stage 0 to produce the orphan-unit run, "
                            + "got "
                            + result.executionDiagnostics().stageUsed());
            assertEquals(
                    Set.of(Path.of("svc-a/src/main/java/App.java")), result.rawDiffs().keySet());
            assertEquals("class App { }\n", readText(unit.resolve("src/main/java/App.java")));
            Duration estimatedTimeSaved = result.executionDiagnostics().estimatedTimeSaved();
            assertNotNull(estimatedTimeSaved);
            assertTrue(estimatedTimeSaved.compareTo(Duration.ZERO) > 0);
        } finally {
            deleteRecursively(projectDir);
            deleteRecursively(cacheDir);
        }
    }

    // Root-less monorepos: the root has no build descriptor, every build unit lives in a
    // subdirectory and relies on the shared root wrapper (no per-unit wrapper). These exercise
    // orphan discovery, per-unit dispatch, root-wrapper fallback, diff rebasing, and implicit
    // root rewrite.yaml resolution (no --rewrite-config passed) against the REAL plugins.

    @Test
    @DisplayName("real plugin: root-less Gradle monorepo runs Stage 0 in every unit")
    @DisabledOnOs(OS.WINDOWS)
    void realPluginRootLessGradleMonorepoRunsStage0InEveryUnit() throws Exception {
        runRootlessScenario(
                List.of(
                        new OrphanUnit("svc-a", OrphanTool.GRADLE),
                        new OrphanUnit("svc-b", OrphanTool.GRADLE)),
                new WrapperSet(true, false));
    }

    @Test
    @DisplayName("real plugin: root-less Maven monorepo runs Stage 0 in every unit")
    @DisabledOnOs(OS.WINDOWS)
    void realPluginRootLessMavenMonorepoRunsStage0InEveryUnit() throws Exception {
        runRootlessScenario(
                List.of(
                        new OrphanUnit("svc-a", OrphanTool.MAVEN),
                        new OrphanUnit("svc-b", OrphanTool.MAVEN)),
                new WrapperSet(false, true));
    }

    @Test
    @DisplayName("real plugin: root-less mixed Gradle+Maven monorepo runs Stage 0 in every unit")
    @DisabledOnOs(OS.WINDOWS)
    void realPluginRootLessMixedGradleMavenMonorepoRunsStage0InEveryUnit() throws Exception {
        runRootlessScenario(
                List.of(
                        new OrphanUnit("svc-gradle", OrphanTool.GRADLE),
                        new OrphanUnit("svc-maven", OrphanTool.MAVEN)),
                new WrapperSet(true, true));
    }

    private static void runRootlessScenario(List<OrphanUnit> units, WrapperSet wrappers)
            throws Exception {
        requireMavenCentralReachable();
        Path projectDir = Files.createTempDirectory("real-plugin-rootless-");
        Path cacheDir = Files.createTempDirectory("real-plugin-rootless-cache-");
        try {
            for (OrphanUnit unit : units) {
                setUpOrphanUnit(projectDir, unit.name(), unit.tool());
            }
            installRootWrapper(projectDir, wrappers);
            writeFindAndReplaceRecipe(projectDir, "class App{}", "class App { }");
            assertRootlessMonorepo(
                    projectDir, cacheDir, units.stream().map(OrphanUnit::name).toList());
        } finally {
            deleteRecursively(projectDir);
            deleteRecursively(cacheDir);
        }
    }

    @Test
    @DisplayName(
            "real plugin: root-less Gradle monorepo applies a recipe to build.gradle in every"
                    + " unit")
    @DisabledOnOs(OS.WINDOWS)
    void realPluginRootLessGradleMonorepoAppliesARecipeToBuildGradleInEveryUnit() throws Exception {
        requireMavenCentralReachable();
        Path projectDir = Files.createTempDirectory("real-plugin-rootless-buildgradle-");
        Path cacheDir = Files.createTempDirectory("real-plugin-rootless-buildgradle-cache-");
        List<String> units = List.of("svc-a", "svc-b");
        try {
            // Each unit is an independent Groovy-DSL Gradle build; the recipe rewrites a marker
            // in build.gradle (not the .java source), so the only diffs are build-file diffs.
            for (String name : units) {
                Path unit = projectDir.resolve(name);
                unit.resolve("src/main/java").toFile().mkdirs();
                writeText(unit.resolve("settings.gradle"), "rootProject.name = '" + name + "'\n");
                writeText(unit.resolve("build.gradle"), "plugins { id 'java' }\n// MARKER\n");
                writeText(unit.resolve("src/main/java/App.java"), "class App {}\n");
            }
            installRootWrapper(projectDir, new WrapperSet(true, false));
            writeFindAndReplaceRecipe(projectDir, "// MARKER", "// REPLACED");

            RunResult result =
                    RewriteRunner.builder()
                            .projectDir(projectDir)
                            .activeRecipe("com.example.integration.FindAndReplace")
                            .cacheDir(cacheDir)
                            .build()
                            .run();

            assertEquals(
                    UsedExecutionStage.PLUGIN,
                    result.executionDiagnostics().stageUsed(),
                    "Expected Stage 0 to produce the run, "
                            + "got "
                            + result.executionDiagnostics().stageUsed());
            Set<Path> expectedKeys = new LinkedHashSet<>();
            for (String it : units) {
                expectedKeys.add(Path.of(it + "/build.gradle"));
            }
            assertEquals(
                    expectedKeys,
                    result.rawDiffs().keySet(),
                    "Expected one rebased build.gradle diff per orphan unit");
            for (String name : units) {
                assertEquals(
                        "plugins { id 'java' }\n// REPLACED\n",
                        readText(projectDir.resolve(name + "/build.gradle")),
                        "Unexpected build.gradle content for " + name);
            }
            Duration estimatedTimeSaved = result.executionDiagnostics().estimatedTimeSaved();
            assertNotNull(estimatedTimeSaved);
            assertTrue(estimatedTimeSaved.compareTo(Duration.ZERO) > 0);
        } finally {
            deleteRecursively(projectDir);
            deleteRecursively(cacheDir);
        }
    }

    // ─── File-private helpers of the Kotlin spec ──────────────────────────────

    private enum OrphanTool {
        GRADLE,
        MAVEN
    }

    private enum MultiModuleBuildTool {
        GRADLE("Gradle"),
        MAVEN("Maven");

        private final String displayName;

        MultiModuleBuildTool(String displayName) {
            this.displayName = displayName;
        }

        String displayName() {
            return displayName;
        }
    }

    private record WrapperSet(boolean gradle, boolean maven) {}

    // NOTE(java-port): replaces the Kotlin `Pair<String, OrphanTool>` unit entries.
    private record OrphanUnit(String name, OrphanTool tool) {}

    private enum ProbeBuildTool {
        GRADLE,
        MAVEN
    }

    private record ExecutorProbeRow(long processId, long maximumHeapBytes, String inputArguments) {}

    private static final String EXECUTOR_PROBE_GROUP =
            "io.github.skhokhlov.rewriterunner.integration";
    private static final String EXECUTOR_PROBE_ARTIFACT = "executor-probe";
    private static final String EXECUTOR_PROBE_VERSION = "1.0.0";
    private static final String EXECUTOR_PROBE_CLASS =
            "io.github.skhokhlov.rewriterunner.integration.probe.ExecutorProbeRecipe";

    /** Kotlin's {@code Iterable.single(predicate)}. */
    private static <T> T single(List<T> items, Predicate<T> predicate) {
        T found = null;
        boolean seen = false;
        for (T item : items) {
            if (predicate.test(item)) {
                if (seen) {
                    throw new IllegalArgumentException(
                            "Collection contains more than one matching element.");
                }
                found = item;
                seen = true;
            }
        }
        if (!seen) {
            throw new NoSuchElementException(
                    "Collection contains no element matching the predicate.");
        }
        return found;
    }

    /** Publishes a test-only Java recipe artifact without adding it to the production build. */
    private static String publishExecutorProbeArtifact(Path repository) throws Exception {
        Path artifactDirectory =
                repository.resolve(
                        EXECUTOR_PROBE_GROUP.replace('.', '/')
                                + "/"
                                + EXECUTOR_PROBE_ARTIFACT
                                + "/"
                                + EXECUTOR_PROBE_VERSION);
        Files.createDirectories(artifactDirectory);
        Path jar =
                artifactDirectory.resolve(
                        EXECUTOR_PROBE_ARTIFACT + "-" + EXECUTOR_PROBE_VERSION + ".jar");
        String classResource = EXECUTOR_PROBE_CLASS.replace('.', '/') + ".class";
        InputStream classBytes =
                Thread.currentThread().getContextClassLoader().getResourceAsStream(classResource);
        if (classBytes == null) {
            throw new IllegalArgumentException(
                    "Could not load compiled test probe class " + classResource);
        }
        try (JarOutputStream output = new JarOutputStream(Files.newOutputStream(jar))) {
            output.putNextEntry(new JarEntry(classResource));
            try (InputStream input = classBytes) {
                input.transferTo(output);
            }
            output.closeEntry();
        }
        writeText(
                artifactDirectory.resolve(
                        EXECUTOR_PROBE_ARTIFACT + "-" + EXECUTOR_PROBE_VERSION + ".pom"),
                String.join(
                        "\n",
                        "<project xmlns=\"http://maven.apache.org/POM/4.0.0\">",
                        "  <modelVersion>4.0.0</modelVersion>",
                        "  <groupId>" + EXECUTOR_PROBE_GROUP + "</groupId>",
                        "  <artifactId>" + EXECUTOR_PROBE_ARTIFACT + "</artifactId>",
                        "  <version>" + EXECUTOR_PROBE_VERSION + "</version>",
                        "</project>"));
        writeText(
                artifactDirectory.getParent().resolve("maven-metadata.xml"),
                String.join(
                        "\n",
                        "<metadata>",
                        "  <groupId>" + EXECUTOR_PROBE_GROUP + "</groupId>",
                        "  <artifactId>" + EXECUTOR_PROBE_ARTIFACT + "</artifactId>",
                        "  <versioning>",
                        "    <latest>" + EXECUTOR_PROBE_VERSION + "</latest>",
                        "    <release>" + EXECUTOR_PROBE_VERSION + "</release>",
                        "    <versions><version>"
                                + EXECUTOR_PROBE_VERSION
                                + "</version></versions>",
                        "    <lastUpdated>20261028000000</lastUpdated>",
                        "  </versioning>",
                        "</metadata>"));
        return EXECUTOR_PROBE_GROUP + ":" + EXECUTOR_PROBE_ARTIFACT + ":" + EXECUTOR_PROBE_VERSION;
    }

    private static void setUpProbeProject(
            Path projectDir, ProbeBuildTool tool, Path repository, Path probeOutput) {
        projectDir.resolve("src/main/java/com/example").toFile().mkdirs();
        writeText(projectDir.resolve("src/main/java/com/example/App.java"), "class App {}\n");
        writeText(
                projectDir.resolve("rewrite.yaml"),
                String.join(
                        "\n",
                        "---",
                        "type: specs.openrewrite.org/v1beta/recipe",
                        "name: com.example.ExecutorProbe",
                        "recipeList:",
                        "  - " + EXECUTOR_PROBE_CLASS + ":",
                        "      outputFile: \"" + probeOutput.toAbsolutePath() + "\""));
        switch (tool) {
            case GRADLE -> {
                writeText(
                        projectDir.resolve("settings.gradle.kts"),
                        "rootProject.name = \"probe\"\n");
                writeText(projectDir.resolve("build.gradle.kts"), "plugins { java }\n");
            }
            case MAVEN ->
                    writeText(
                            projectDir.resolve("pom.xml"),
                            String.join(
                                    "\n",
                                    "<project xmlns=\"http://maven.apache.org/POM/4.0.0\">",
                                    "  <modelVersion>4.0.0</modelVersion>",
                                    "  <groupId>com.example</groupId>",
                                    "  <artifactId>probe</artifactId>",
                                    "  <version>1.0.0</version>",
                                    "  <repositories>",
                                    "    <repository>",
                                    "      <id>executor-probe</id>",
                                    "      <url>" + repository.toUri() + "</url>",
                                    "    </repository>",
                                    "  </repositories>",
                                    "</project>"));
        }
    }

    private static List<ExecutorProbeRow> readProbeRows(Path file) throws IOException {
        assertTrue(Files.isRegularFile(file), "Probe output was not created: " + file);
        List<ExecutorProbeRow> rows = new ArrayList<>();
        for (String line : Files.readAllLines(file)) {
            if (line.isBlank()) {
                continue;
            }
            String[] fields = line.split(Pattern.quote("|"), 3);
            if (fields.length != 3) {
                throw new IllegalArgumentException("Malformed executor probe row: " + line);
            }
            rows.add(
                    new ExecutorProbeRow(
                            Long.parseLong(fields[0]), Long.parseLong(fields[1]), fields[2]));
        }
        return rows;
    }

    private static final Path ROOT_SOURCE = Path.of("src/main/java/com/example/Root.java");
    private static final Path LIB_KEEP_SOURCE = Path.of("lib/src/main/java/com/example/Keep.java");
    private static final Path LIB_SKIP_SOURCE = Path.of("lib/src/main/java/com/example/Skip.java");

    /** Lays out a single orphan build unit (Gradle or Maven) under projectDir/name. */
    private static void setUpOrphanUnit(Path projectDir, String name, OrphanTool tool) {
        Path unit = projectDir.resolve(name);
        unit.resolve("src/main/java").toFile().mkdirs();
        writeText(unit.resolve("src/main/java/App.java"), "class App{}\n");
        switch (tool) {
            case GRADLE -> {
                writeText(
                        unit.resolve("settings.gradle.kts"),
                        "rootProject.name = \"" + name + "\"\n");
                writeText(unit.resolve("build.gradle.kts"), "plugins { java }\n");
            }
            case MAVEN ->
                    writeText(
                            unit.resolve("pom.xml"),
                            String.join(
                                    "\n",
                                    "<?xml version=\"1.0\" encoding=\"UTF-8\"?>",
                                    "<project>",
                                    "  <modelVersion>4.0.0</modelVersion>",
                                    "  <groupId>com.example</groupId>",
                                    "  <artifactId>" + name + "</artifactId>",
                                    "  <version>1.0-SNAPSHOT</version>",
                                    "</project>"));
        }
    }

    /**
     * Installs shared wrapper shims at the repository projectDir (not inside the units). Orphan
     * units carry no wrapper, so the 2-arg {@code resolve{Gradle,Maven}Command} resolvers must fall
     * back to these root wrappers — the realistic root-less monorepo layout.
     */
    private static void installRootWrapper(Path projectDir, WrapperSet wrappers)
            throws IOException {
        if (wrappers.gradle()) {
            Path gradleBin = ToolchainCache.gradleHome().resolve("bin/gradle").toAbsolutePath();
            Path gradlew = projectDir.resolve("gradlew");
            writeText(gradlew, "#!/bin/sh\nexec \"" + gradleBin + "\" \"$@\"\n");
            Files.setPosixFilePermissions(gradlew, POSIX_EXECUTABLE);
        }
        if (wrappers.maven()) {
            Path mvnBin = ToolchainCache.mavenHome().resolve("bin/mvn").toAbsolutePath();
            Path mvnw = projectDir.resolve("mvnw");
            writeText(mvnw, "#!/bin/sh\nexec \"" + mvnBin + "\" \"$@\"\n");
            Files.setPosixFilePermissions(mvnw, POSIX_EXECUTABLE);
        }
    }

    private static void runMultiModuleExclusionScenario(
            MultiModuleBuildTool tool,
            List<String> excludePaths,
            Set<Path> expectedChangedPaths,
            Set<Path> expectedUnchangedPaths)
            throws Exception {
        requireMavenCentralReachable();
        Path projectDir = Files.createTempDirectory("real-plugin-exclusions-");
        Path cacheDir = Files.createTempDirectory("real-plugin-exclusions-cache-");
        try {
            setUpMultiModuleExclusionProject(projectDir, tool);
            installRealWrapper(projectDir);

            RunResult result =
                    RewriteRunner.builder()
                            .projectDir(projectDir)
                            .activeRecipe("com.example.integration.FindAndReplace")
                            .cacheDir(cacheDir)
                            .rewriteConfig(projectDir.resolve("rewrite.yaml"))
                            .excludePaths(excludePaths)
                            .build()
                            .run();

            assertEquals(
                    UsedExecutionStage.PLUGIN,
                    result.executionDiagnostics().stageUsed(),
                    "Expected Stage 0 to produce the "
                            + tool.displayName()
                            + " exclusion run, "
                            + "got "
                            + result.executionDiagnostics().stageUsed());
            assertEquals(
                    expectedChangedPaths,
                    result.rawDiffs().keySet(),
                    "Unexpected changed paths for "
                            + tool.displayName()
                            + " exclusions "
                            + excludePaths);
            for (Path path : expectedChangedPaths) {
                assertEquals(
                        sourceAfter(path),
                        readText(projectDir.resolve(path)),
                        "Expected " + path + " to be rewritten");
            }
            for (Path path : expectedUnchangedPaths) {
                assertFalse(
                        result.rawDiffs().containsKey(path),
                        "Excluded path " + path + " should not be present in raw diffs");
                assertEquals(
                        sourceBefore(path),
                        readText(projectDir.resolve(path)),
                        "Expected " + path + " to remain untouched");
            }
            Duration estimatedTimeSaved = result.executionDiagnostics().estimatedTimeSaved();
            assertNotNull(estimatedTimeSaved);
            assertTrue(estimatedTimeSaved.compareTo(Duration.ZERO) > 0);
        } finally {
            deleteRecursively(projectDir);
            deleteRecursively(cacheDir);
        }
    }

    private static void setUpMultiModuleExclusionProject(
            Path projectDir, MultiModuleBuildTool tool) {
        switch (tool) {
            case GRADLE -> setUpGradleMultiModuleExclusionProject(projectDir);
            case MAVEN -> setUpMavenMultiModuleExclusionProject(projectDir);
        }
        writeClassSpacingRecipe(projectDir);
    }

    private static void setUpGradleMultiModuleExclusionProject(Path projectDir) {
        writeText(
                projectDir.resolve("settings.gradle.kts"),
                "rootProject.name = \"multi-exclusions\"\ninclude(\"lib\")\n");
        writeText(
                projectDir.resolve("build.gradle.kts"),
                "plugins { java }\nsubprojects { apply(plugin = \"java\") }\n");
        projectDir.resolve("lib").toFile().mkdirs();
        writeText(projectDir.resolve("lib/build.gradle.kts"), "");
        writeMultiModuleSources(projectDir);
    }

    private static void setUpMavenMultiModuleExclusionProject(Path projectDir) {
        writeText(
                projectDir.resolve("pom.xml"),
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.example</groupId>
                  <artifactId>parent</artifactId>
                  <version>1.0-SNAPSHOT</version>
                  <packaging>pom</packaging>
                  <modules>
                    <module>lib</module>
                  </modules>
                </project>\
                """);
        projectDir.resolve("lib").toFile().mkdirs();
        writeText(
                projectDir.resolve("lib/pom.xml"),
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <parent>
                    <groupId>com.example</groupId>
                    <artifactId>parent</artifactId>
                    <version>1.0-SNAPSHOT</version>
                  </parent>
                  <artifactId>lib</artifactId>
                </project>\
                """);
        writeMultiModuleSources(projectDir);
    }

    private static void writeMultiModuleSources(Path projectDir) {
        Path rootParent = ROOT_SOURCE.getParent();
        if (rootParent != null) {
            projectDir.resolve(rootParent).toFile().mkdirs();
        }
        Path libKeepParent = LIB_KEEP_SOURCE.getParent();
        if (libKeepParent != null) {
            projectDir.resolve(libKeepParent).toFile().mkdirs();
        }
        for (Path path : List.of(ROOT_SOURCE, LIB_KEEP_SOURCE, LIB_SKIP_SOURCE)) {
            writeText(projectDir.resolve(path), sourceBefore(path));
        }
    }

    private static String sourceBefore(Path path) {
        String fileName = path.getFileName().toString();
        String className =
                fileName.endsWith(".java")
                        ? fileName.substring(0, fileName.length() - ".java".length())
                        : fileName;
        return "class " + className + "{}\n";
    }

    private static String sourceAfter(Path path) {
        return sourceBefore(path).replace("{}", " { }");
    }

    private static void writeClassSpacingRecipe(Path dir) {
        writeText(
                dir.resolve("rewrite.yaml"),
                """
                ---
                type: specs.openrewrite.org/v1beta/recipe
                name: com.example.integration.FindAndReplace
                recipeList:
                  - org.openrewrite.text.FindAndReplace:
                      find: 'class ([A-Za-z]+)\\{\\}'
                      replace: 'class $1 { }'
                      regex: true\
                """);
    }

    /**
     * Runs {@link RewriteRunner} over a root-less monorepo and asserts Stage 0 covered every unit:
     * the run is attributed to the plugin, each unit's diff is rebased to the repo root, every
     * source is rewritten on disk, and a positive estimated-time-saved is reported. No {@code
     * --rewrite-config} is passed, so this also covers implicit root {@code rewrite.yaml}
     * resolution for orphan units.
     */
    private static void assertRootlessMonorepo(
            Path projectDir, Path cacheDir, List<String> unitDirs) {
        RunResult result =
                RewriteRunner.builder()
                        .projectDir(projectDir)
                        .activeRecipe("com.example.integration.FindAndReplace")
                        .cacheDir(cacheDir)
                        .build()
                        .run();

        assertEquals(
                UsedExecutionStage.PLUGIN,
                result.executionDiagnostics().stageUsed(),
                "Expected Stage 0 to produce the root-less monorepo run, "
                        + "got "
                        + result.executionDiagnostics().stageUsed());
        Set<Path> expectedKeys = new LinkedHashSet<>();
        for (String it : unitDirs) {
            expectedKeys.add(Path.of(it + "/src/main/java/App.java"));
        }
        assertEquals(
                expectedKeys,
                result.rawDiffs().keySet(),
                "Expected one rebased diff per orphan unit");
        for (String unit : unitDirs) {
            assertEquals(
                    "class App { }\n",
                    readText(projectDir.resolve(unit + "/src/main/java/App.java")),
                    "Unexpected content for " + unit);
        }
        Duration estimatedTimeSaved = result.executionDiagnostics().estimatedTimeSaved();
        assertNotNull(estimatedTimeSaved);
        assertTrue(estimatedTimeSaved.compareTo(Duration.ZERO) > 0);
    }

    private static void runRealPluginScenario(PluginScenario scenario, boolean dryRun)
            throws Exception {
        requireMavenCentralReachable();
        Path projectDir = Files.createTempDirectory("real-plugin-");
        Path cacheDir = Files.createTempDirectory("real-plugin-cache-");
        try {
            scenario.setUpProject().accept(projectDir);
            installRealWrapper(projectDir);

            Map<String, String> sourcesBefore = new LinkedHashMap<>();
            for (String relPath : scenario.expectedAfterFiles().keySet()) {
                sourcesBefore.put(relPath, readText(projectDir.resolve(relPath)));
            }

            RewriteRunner.Builder builder =
                    RewriteRunner.builder()
                            .projectDir(projectDir)
                            .activeRecipe(scenario.activeRecipe())
                            .recipeArtifacts(scenario.recipeArtifacts())
                            .cacheDir(cacheDir)
                            .dryRun(dryRun);
            Path rewriteYaml = projectDir.resolve("rewrite.yaml");
            if (Files.exists(rewriteYaml)) {
                builder.rewriteConfig(rewriteYaml);
            }

            RunResult result = builder.build().run();

            // Core invariant for this suite: Stage 0 (the real plugin) MUST have produced the run.
            // If this ever fails, the fallback LST pipeline silently took over and the on-disk
            // content assertions below would still pass — which is exactly the gap this suite
            // exists to close.
            assertEquals(
                    UsedExecutionStage.PLUGIN,
                    result.executionDiagnostics().stageUsed(),
                    "Expected Stage 0 to produce the run for '"
                            + scenario.name()
                            + "', "
                            + "got "
                            + result.executionDiagnostics().stageUsed());
            assertTrue(
                    result.hasChanges(),
                    "Stage 0 reported no changes for scenario '"
                            + scenario.name()
                            + "'; "
                            + "expected "
                            + scenario.expectedAfterFiles().size()
                            + " file(s) modified");
            if (!dryRun) {
                Duration estimatedTimeSaved = result.executionDiagnostics().estimatedTimeSaved();
                assertNotNull(
                        estimatedTimeSaved,
                        "Expected Stage 0 to read estimated time saved for '"
                                + scenario.name()
                                + "'");
                assertTrue(
                        estimatedTimeSaved.compareTo(Duration.ZERO) > 0,
                        "Expected positive estimated time saved for '"
                                + scenario.name()
                                + "', "
                                + "got "
                                + estimatedTimeSaved);
            }

            if (dryRun) {
                // Sources on disk must be untouched — Stage 0 dry-run only emits diffs.
                for (Map.Entry<String, String> entry : sourcesBefore.entrySet()) {
                    String relPath = entry.getKey();
                    assertEquals(
                            entry.getValue(),
                            readText(projectDir.resolve(relPath)),
                            "Source " + relPath + " was mutated during dry-run");
                }
                String joinedDiffs = String.join("\n", result.rawDiffs().values());
                for (String fragment : scenario.expectedDryRunDiffContains()) {
                    assertTrue(
                            joinedDiffs.contains(fragment),
                            "Expected dry-run diff to contain '" + fragment + "':\n" + joinedDiffs);
                }
            } else {
                for (Map.Entry<String, String> entry : scenario.expectedAfterFiles().entrySet()) {
                    String relPath = entry.getKey();
                    assertEquals(
                            entry.getValue(),
                            readText(projectDir.resolve(relPath)),
                            "Unexpected content for " + relPath);
                }
            }
        } finally {
            deleteRecursively(projectDir);
            deleteRecursively(cacheDir);
        }
    }

    /**
     * Writes a thin shim {@code gradlew} and/or {@code mvnw} in projectDir that exec's the real
     * Maven/Gradle distribution downloaded by {@link ToolchainCache}. The shim is sufficient for
     * the OpenRewrite plugin strategies, which only need a callable wrapper script (they do not
     * introspect the adjacent {@code .mvn/} or {@code gradle/wrapper/} directories).
     */
    static void installRealWrapper(Path projectDir) {
        boolean hasMaven = projectDir.resolve("pom.xml").toFile().exists();
        boolean hasGradle =
                projectDir.resolve("build.gradle.kts").toFile().exists()
                        || projectDir.resolve("build.gradle").toFile().exists()
                        || projectDir.resolve("settings.gradle.kts").toFile().exists()
                        || projectDir.resolve("settings.gradle").toFile().exists();

        try {
            if (hasMaven) {
                Path mvnBin = ToolchainCache.mavenHome().resolve("bin/mvn").toAbsolutePath();
                Path mvnw = projectDir.resolve("mvnw");
                writeText(mvnw, "#!/bin/sh\nexec \"" + mvnBin + "\" \"$@\"\n");
                Files.setPosixFilePermissions(mvnw, POSIX_EXECUTABLE);
            }
            if (hasGradle) {
                Path gradleBin = ToolchainCache.gradleHome().resolve("bin/gradle").toAbsolutePath();
                Path gradlew = projectDir.resolve("gradlew");
                writeText(gradlew, "#!/bin/sh\nexec \"" + gradleBin + "\" \"$@\"\n");
                Files.setPosixFilePermissions(gradlew, POSIX_EXECUTABLE);
            }
        } catch (IOException e) {
            throw Unchecked.rethrow(e);
        }
    }

    /**
     * HEAD-checks Maven Central with a 3-second timeout. The real-plugin lane is authoritative once
     * selected, so an unavailable prerequisite is a test failure rather than an assumption skip.
     */
    @SuppressWarnings("deprecation") // java.net.URL(String): same call as the Kotlin original
    static void requireMavenCentralReachable() {
        try {
            HttpURLConnection conn =
                    (HttpURLConnection)
                            new URL("https://repo.maven.apache.org/maven2/").openConnection();
            conn.setConnectTimeout(3_000);
            conn.setReadTimeout(3_000);
            conn.setRequestMethod("HEAD");
            conn.connect();
            int code = conn.getResponseCode();
            conn.disconnect();
            if (!(code >= 200 && code <= 499)) {
                throw new IllegalStateException("Maven Central returned HTTP " + code);
            }
        } catch (Exception e) {
            throw new IllegalStateException("Maven Central not reachable: " + e.getMessage(), e);
        }
    }
}
