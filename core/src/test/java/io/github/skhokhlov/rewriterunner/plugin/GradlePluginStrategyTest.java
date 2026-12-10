package io.github.skhokhlov.rewriterunner.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.NoOpRunnerLogger;
import io.github.skhokhlov.rewriterunner.Unchecked;
import io.github.skhokhlov.rewriterunner.config.RepositoryConfig;
import io.github.skhokhlov.rewriterunner.config.ToolConfigDefaults;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

class GradlePluginStrategyTest {
    private Path projectDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("gps-");
        Files.writeString(projectDir.resolve("build.gradle.kts"), "");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
    }

    @Test
    @DisplayName("generateInitScript wires recipe, artifacts, repositories, and config")
    void generateInitScriptWiresRecipeArtifactsRepositoriesAndConfig() throws Exception {
        Path config = Files.createTempFile("rewrite", ".yml");
        GradlePluginStrategy strategy =
                new GradlePluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_GRADLE_PLUGIN_VERSION);

        Path initScript =
                strategy.generateInitScript(
                        "com.example.Recipe",
                        List.of("com.example:recipes:1.0.0"),
                        config,
                        false,
                        List.of(new RepositoryConfig("https://repo.example.com/maven")));

        String text = readText(initScript);
        assertTrue(text.contains("classpath(\"org.openrewrite:plugin:"));
        assertTrue(text.contains("exportDatatables = true"));
        assertTrue(text.contains("activeRecipe(\"com.example.Recipe\")"));
        assertTrue(text.contains("add(\"rewrite\", \"com.example:recipes:1.0.0\")"));
        assertTrue(text.contains("configFile = file("));
        assertTrue(text.contains("https://repo.example.com/maven"));
        assertTrue(!text.contains("mavenCentral()"));
        assertTrue(!text.contains("gradlePluginPortal()"));
    }

    static Stream<Arguments> recipeCoordinates() {
        return Stream.of(
                Arguments.of("com.example:recipes:LATEST", "com.example:recipes:latest.release"),
                Arguments.of("com.example:recipes:latest", "com.example:recipes:latest.release"),
                Arguments.of("com.example:recipes:LaTeSt", "com.example:recipes:latest.release"),
                Arguments.of("com.example:recipes", "com.example:recipes:latest.release"),
                Arguments.of("com.example:recipes:1.0.0", "com.example:recipes:1.0.0"),
                Arguments.of(
                        "com.example:recipes:1.1-SNAPSHOT", "com.example:recipes:1.1-SNAPSHOT"),
                Arguments.of(
                        "com.example:recipes:latest.release", "com.example:recipes:latest.release"),
                Arguments.of("com.example:recipes:1.+", "com.example:recipes:1.+"),
                Arguments.of("com.example:recipes:[1.0,2.0)", "com.example:recipes:[1.0,2.0)"),
                Arguments.of("com.example:LATEST:1.0", "com.example:LATEST:1.0"),
                Arguments.of(
                        "com.example:recipes:1.0:tests@jar", "com.example:recipes:1.0:tests@jar"));
    }

    // NOTE(java-port): Kotest registered one test per pair via listOf(...).forEach { test(...) };
    // the invocation display name reproduces the Kotest test name.
    @ParameterizedTest(
            name = "generateInitScript renders recipe coordinate {0}",
            quoteTextArguments = false)
    @MethodSource("recipeCoordinates")
    @DisplayName("generateInitScript renders recipe coordinate")
    void generateInitScriptRendersRecipeCoordinate(String input, String expected) throws Exception {
        GradlePluginStrategy strategy =
                new GradlePluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_GRADLE_PLUGIN_VERSION);
        Path initScript =
                strategy.generateInitScript(
                        "com.example.Recipe",
                        List.of(input, "com.example:other:2.0"),
                        null,
                        false,
                        List.of());
        try {
            List<String> declarations =
                    Arrays.stream(readText(initScript).split("\r\n|\n|\r", -1))
                            .map(String::strip)
                            .filter(it -> it.startsWith("add(\"rewrite\","))
                            .toList();
            assertEquals(
                    List.of(
                            "add(\"rewrite\", \"" + expected + "\")",
                            "add(\"rewrite\", \"com.example:other:2.0\")"),
                    declarations);
        } finally {
            Files.deleteIfExists(initScript);
        }
    }

    @Test
    @DisplayName("generateInitScript uses configured rewrite Gradle plugin version")
    void generateInitScriptUsesConfiguredRewriteGradlePluginVersion() throws Exception {
        GradlePluginStrategy strategy =
                new GradlePluginStrategy(
                        NoOpRunnerLogger.INSTANCE, ToolConfigDefaults.PLUGIN_RUN_TIMEOUT, "7.20.0");

        Path initScript =
                strategy.generateInitScript("com.example.Recipe", List.of(), null, true, List.of());

        String text = readText(initScript);
        assertTrue(text.contains("classpath(\"org.openrewrite:plugin:7.20.0\")"));
    }

    @Test
    @DisplayName("generateInitScript adds repositories for plugin management and all projects")
    void generateInitScriptAddsRepositoriesForPluginManagementAndAllProjects() throws Exception {
        GradlePluginStrategy strategy =
                new GradlePluginStrategy(
                        NoOpRunnerLogger.INSTANCE, ToolConfigDefaults.PLUGIN_RUN_TIMEOUT, "7.20.0");

        Path initScript =
                strategy.generateInitScript(
                        "com.example.Recipe",
                        List.of(),
                        null,
                        true,
                        List.of(
                                new RepositoryConfig(
                                        "https://repo.example.com/maven", "alice", "secret")));

        String text = readText(initScript);
        assertTrue(text.contains("gradle.beforeSettings { settings ->"));
        assertTrue(text.contains("settings.pluginManagement {"));
        assertTrue(text.contains("settings.dependencyResolutionManagement {"));
        assertTrue(text.contains("allprojects {"));
        assertEquals(4, countMatches(Pattern.compile("\\bmavenCentral\\(\\)"), text));
        assertEquals(4, countMatches(Pattern.compile("\\bgradlePluginPortal\\(\\)"), text));
        assertEquals(
                4,
                countMatches(
                        Pattern.compile(Pattern.quote("https://repo.example.com/maven")), text));
        assertEquals(4, countMatches(Pattern.compile(Pattern.quote("username = \"alice\"")), text));
        assertEquals(
                4, countMatches(Pattern.compile(Pattern.quote("password = \"secret\"")), text));
    }

    @Test
    @DisplayName("generateInitScript emits exclusion lines inside rewrite block when paths present")
    void generateInitScriptEmitsExclusionLinesInsideRewriteBlockWhenPathsPresent()
            throws Exception {
        GradlePluginStrategy strategy =
                new GradlePluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_GRADLE_PLUGIN_VERSION);

        Path initScript =
                strategy.generateInitScript(
                        "com.example.Recipe",
                        List.of(),
                        null,
                        true,
                        List.of(),
                        List.of("**/generated/**", "src/test/**"));

        String text = readText(initScript);
        // Locate the rewrite { } block bound to rootProject and assert exclusions live there.
        int rewriteStart = text.indexOf("rewrite {");
        assertTrue(rewriteStart >= 0, "rewrite { } block missing");
        int rewriteEnd = text.indexOf("    }", rewriteStart);
        assertTrue(rewriteEnd > rewriteStart);
        String rewriteBody = text.substring(rewriteStart, rewriteEnd);
        assertTrue(
                rewriteBody.contains("exclusion(\"**/generated/**\")"),
                "Expected exclusion line for **/generated/** inside rewrite { }: " + rewriteBody);
        assertTrue(
                rewriteBody.contains("exclusion(\"src/test/**\")"),
                "Expected exclusion line for src/test/** inside rewrite { }: " + rewriteBody);
    }

    @Test
    @DisplayName("generateInitScript emits no exclusion lines when paths empty")
    void generateInitScriptEmitsNoExclusionLinesWhenPathsEmpty() throws Exception {
        GradlePluginStrategy strategy =
                new GradlePluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_GRADLE_PLUGIN_VERSION);

        Path initScript =
                strategy.generateInitScript(
                        "com.example.Recipe", List.of(), null, true, List.of(), List.of());

        String text = readText(initScript);
        assertTrue(!text.contains("exclusion("), "No exclusion lines expected: " + text);
    }

    @Test
    @DisplayName("generateInitScript replaces plainTextMasks inside rewrite block")
    void generateInitScriptReplacesPlainTextMasksInsideRewriteBlock() throws Exception {
        GradlePluginStrategy strategy =
                new GradlePluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_GRADLE_PLUGIN_VERSION);

        Path initScript =
                strategy.generateInitScript(
                        "com.example.Recipe",
                        List.of(),
                        null,
                        true,
                        List.of(),
                        List.of(),
                        List.of("**/CODEOWNERS", "**/*.txt"));

        String text = readText(initScript);
        int rewriteStart = text.indexOf("rewrite {");
        assertTrue(rewriteStart >= 0, "rewrite { } block missing");
        int rewriteEnd = text.indexOf("    }", rewriteStart);
        assertTrue(rewriteEnd > rewriteStart);
        String rewriteBody = text.substring(rewriteStart, rewriteEnd);
        assertTrue(
                rewriteBody.contains("plainTextMasks.clear()"),
                "Expected plainTextMasks.clear() inside rewrite { }: " + rewriteBody);
        assertTrue(
                rewriteBody.contains("plainTextMask(\"**/CODEOWNERS\")"),
                "Expected CODEOWNERS plainTextMask inside rewrite { }: " + rewriteBody);
        assertTrue(
                rewriteBody.contains("plainTextMask(\"**/*.txt\")"),
                "Expected txt plainTextMask inside rewrite { }: " + rewriteBody);
    }

    @Test
    @DisplayName("generateInitScript omits plainTextMask lines when masks empty")
    void generateInitScriptOmitsPlainTextMaskLinesWhenMasksEmpty() throws Exception {
        GradlePluginStrategy strategy =
                new GradlePluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_GRADLE_PLUGIN_VERSION);

        Path initScript =
                strategy.generateInitScript(
                        "com.example.Recipe",
                        List.of(),
                        null,
                        true,
                        List.of(),
                        List.of(),
                        List.of());

        String text = readText(initScript);
        assertTrue(!text.contains("plainTextMasks.clear()"), "No clear expected: " + text);
        assertTrue(!text.contains("plainTextMask("), "No plainTextMask lines expected: " + text);
    }

    @Test
    @DisplayName("generateInitScript escapes Groovy specials in glob patterns")
    void generateInitScriptEscapesGroovySpecialsInGlobPatterns() throws Exception {
        GradlePluginStrategy strategy =
                new GradlePluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_GRADLE_PLUGIN_VERSION);

        Path initScript =
                strategy.generateInitScript(
                        "com.example.Recipe",
                        List.of(),
                        null,
                        true,
                        List.of(),
                        List.of("path\\with\\backslash", "has\"quote", "has$dollar"));

        String text = readText(initScript);
        assertTrue(
                text.contains("exclusion(\"path\\\\with\\\\backslash\")"),
                "Backslashes must be doubled: " + text);
        assertTrue(
                text.contains("exclusion(\"has\\\"quote\")"),
                "Double-quotes must be backslash-escaped: " + text);
        assertTrue(
                text.contains("exclusion(\"has\\$dollar\")"),
                "Groovy dollar sign must be backslash-escaped: " + text);
    }

    @Test
    @DisplayName("generateInitScript adds recipe artifacts to root rewrite configuration only")
    void generateInitScriptAddsRecipeArtifactsToRootRewriteConfigurationOnly() throws Exception {
        GradlePluginStrategy strategy =
                new GradlePluginStrategy(
                        NoOpRunnerLogger.INSTANCE, ToolConfigDefaults.PLUGIN_RUN_TIMEOUT, "7.20.0");

        Path initScript =
                strategy.generateInitScript(
                        "com.example.Recipe",
                        List.of("org.openrewrite.recipe:rewrite-rewrite:0.21.1"),
                        null,
                        true,
                        List.of());

        String text = readText(initScript);
        int allprojectsStart = text.indexOf("allprojects {");
        String allprojectsBody = text.substring(allprojectsStart);
        assertTrue(text.contains("rootProject {"));
        assertEquals(
                1,
                countMatches(
                        Pattern.compile(
                                Pattern.quote(
                                        "apply plugin: org.openrewrite.gradle.RewritePlugin")),
                        text));
        assertTrue(text.indexOf("add(\"rewrite\",") < allprojectsStart);
        assertTrue(!text.contains("rewrite(\"org.openrewrite.recipe:rewrite-rewrite:0.21.1\")"));
        assertTrue(!allprojectsBody.contains("add(\"rewrite\","));
    }

    @Test
    @DisplayName("generateInitScript enables data table export inside rewrite block")
    void generateInitScriptEnablesDataTableExportInsideRewriteBlock() throws Exception {
        GradlePluginStrategy strategy =
                new GradlePluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_GRADLE_PLUGIN_VERSION);

        Path initScript =
                strategy.generateInitScript("com.example.Recipe", List.of(), null, true, List.of());

        String text = readText(initScript);
        int rewriteStart = text.indexOf("rewrite {");
        assertTrue(rewriteStart >= 0, "rewrite { } block missing");
        int rewriteEnd = text.indexOf("    }", rewriteStart);
        assertTrue(rewriteEnd > rewriteStart);
        String rewriteBody = text.substring(rewriteStart, rewriteEnd);
        assertTrue(
                rewriteBody.contains("exportDatatables = true"),
                "Expected data table export inside rewrite { }: " + rewriteBody);
    }

    @Test
    @DisplayName("run returns success and runs apply when dry run patch has changes")
    void runReturnsSuccessAndRunsApplyWhenDryRunPatchHasChanges() throws Exception {
        List<List<String>> commands = new ArrayList<>();
        GradlePluginStrategy strategy =
                new GradlePluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_GRADLE_PLUGIN_VERSION) {
                    @Override
                    public @Nullable Integer execute(
                            Path projectDir,
                            List<String> command,
                            Duration timeout,
                            @Nullable StringBuilder output) {
                        commands.add(command);
                        if (command.contains("rewriteDryRun")) {
                            createDirectories(projectDir.resolve("build/reports/rewrite"));
                            writeText(
                                    projectDir.resolve("build/reports/rewrite/rewrite.patch"),
                                    """
                                    diff --git a/src/A.java b/src/A.java
                                    --- a/src/A.java
                                    +++ b/src/A.java
                                    @@ -1 +1 @@
                                    -class A {}
                                    +class A { }\
                                    """);
                        }
                        return 0;
                    }
                };

        PluginRunResult result =
                strategy.run(
                        projectDir,
                        "com.example.Recipe",
                        List.of(),
                        null,
                        null,
                        false,
                        true,
                        List.of());

        PluginRunResult.Success success = assertInstanceOf(PluginRunResult.Success.class, result);
        assertEquals(
                List.of("rewriteDryRun", "rewriteRun"),
                commands.stream().map(it -> it.get(1)).toList());
        assertEquals(List.of(projectDir.resolve("src/A.java")), success.changedFiles());
    }

    @Test
    @DisplayName("run reads estimated time saved from exported data tables")
    void runReadsEstimatedTimeSavedFromExportedDataTables() throws Exception {
        GradlePluginStrategy strategy =
                new GradlePluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_GRADLE_PLUGIN_VERSION) {
                    @Override
                    public @Nullable Integer execute(
                            Path projectDir,
                            List<String> command,
                            Duration timeout,
                            @Nullable StringBuilder output) {
                        if (command.contains("rewriteDryRun")) {
                            createDirectories(projectDir.resolve("build/reports/rewrite"));
                            writeText(
                                    projectDir.resolve("build/reports/rewrite/rewrite.patch"),
                                    """
                                    diff --git a/src/A.java b/src/A.java
                                    --- a/src/A.java
                                    +++ b/src/A.java
                                    @@ -1 +1 @@
                                    -class A {}
                                    +class A { }\
                                    """);
                            writeGradleDataTable(projectDir, "2024-01-01T00-00-00Z", 125);
                        }
                        return 0;
                    }
                };

        PluginRunResult result =
                strategy.run(
                        projectDir,
                        "com.example.Recipe",
                        List.of(),
                        null,
                        null,
                        true,
                        true,
                        List.of());

        PluginRunResult.Success success = assertInstanceOf(PluginRunResult.Success.class, result);
        assertEquals(Duration.ofSeconds(125), success.estimatedTimeSaved());
    }

    @Test
    @DisplayName("run falls back to Gradle plugin estimate output when data table is absent")
    void runFallsBackToGradlePluginEstimateOutputWhenDataTableIsAbsent() throws Exception {
        GradlePluginStrategy strategy =
                new GradlePluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_GRADLE_PLUGIN_VERSION) {
                    @Override
                    public @Nullable Integer execute(
                            Path projectDir,
                            List<String> command,
                            Duration timeout,
                            @Nullable StringBuilder output) {
                        if (command.contains("rewriteDryRun")) {
                            createDirectories(projectDir.resolve("build/reports/rewrite"));
                            writeText(
                                    projectDir.resolve("build/reports/rewrite/rewrite.patch"),
                                    """
                                    diff --git a/src/A.java b/src/A.java
                                    --- a/src/A.java
                                    +++ b/src/A.java
                                    @@ -1 +1 @@
                                    -class A {}
                                    +class A { }\
                                    """);
                        }
                        if (output != null) {
                            output.append("Estimate time saved: 5m\n");
                        }
                        return 0;
                    }
                };

        PluginRunResult result =
                strategy.run(
                        projectDir,
                        "com.example.Recipe",
                        List.of(),
                        null,
                        null,
                        true,
                        true,
                        List.of());

        PluginRunResult.Success success = assertInstanceOf(PluginRunResult.Success.class, result);
        assertEquals(Duration.ofMinutes(5), success.estimatedTimeSaved());
    }

    @Test
    @DisplayName("run detects patch files emitted by Gradle subprojects")
    void runDetectsPatchFilesEmittedByGradleSubprojects() throws Exception {
        List<List<String>> commands = new ArrayList<>();
        GradlePluginStrategy strategy =
                new GradlePluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_GRADLE_PLUGIN_VERSION) {
                    @Override
                    public @Nullable Integer execute(
                            Path projectDir,
                            List<String> command,
                            Duration timeout,
                            @Nullable StringBuilder output) {
                        commands.add(command);
                        if (command.contains("rewriteDryRun")) {
                            createDirectories(projectDir.resolve("module-a/build/reports/rewrite"));
                            Path patchFile =
                                    projectDir.resolve(
                                            "module-a/build/reports/rewrite/rewrite.patch");
                            writeText(
                                    patchFile,
                                    """
                                    diff --git a/src/main/java/A.java b/src/main/java/A.java
                                    --- a/src/main/java/A.java
                                    +++ b/src/main/java/A.java
                                    @@ -1 +1 @@
                                    -class A {}
                                    +class A { }\
                                    """);
                        }
                        return 0;
                    }
                };

        PluginRunResult result =
                strategy.run(
                        projectDir,
                        "com.example.Recipe",
                        List.of(),
                        null,
                        null,
                        false,
                        true,
                        List.of());

        PluginRunResult.Success success = assertInstanceOf(PluginRunResult.Success.class, result);
        assertEquals(
                List.of("rewriteDryRun", "rewriteRun"),
                commands.stream().map(it -> it.get(1)).toList());
        assertEquals(
                List.of(projectDir.resolve("module-a/src/main/java/A.java")),
                success.changedFiles());
        assertEquals(Set.of(Path.of("module-a/src/main/java/A.java")), success.diffs().keySet());
        assertTrue(
                getValue(success.diffs(), Path.of("module-a/src/main/java/A.java"))
                        .contains("diff --git a/module-a/src/main/java/A.java"));
    }

    @Test
    @DisplayName("run returns no changes when patch file is absent")
    void runReturnsNoChangesWhenPatchFileIsAbsent() throws Exception {
        GradlePluginStrategy strategy =
                new GradlePluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_GRADLE_PLUGIN_VERSION) {
                    @Override
                    public @Nullable Integer execute(
                            Path projectDir,
                            List<String> command,
                            Duration timeout,
                            @Nullable StringBuilder output) {
                        return 0;
                    }
                };

        PluginRunResult result =
                strategy.run(
                        projectDir,
                        "com.example.Recipe",
                        List.of(),
                        null,
                        null,
                        false,
                        true,
                        List.of());

        assertInstanceOf(PluginRunResult.NoChanges.class, result);
    }

    @Test
    @DisplayName("run reports did not run when dry run execution returns null")
    void runReportsDidNotRunWhenDryRunExecutionReturnsNull() throws Exception {
        GradlePluginStrategy strategy =
                new GradlePluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_GRADLE_PLUGIN_VERSION) {
                    @Override
                    public @Nullable Integer execute(
                            Path projectDir,
                            List<String> command,
                            Duration timeout,
                            @Nullable StringBuilder output) {
                        return null;
                    }
                };

        PluginRunResult result =
                strategy.run(
                        projectDir,
                        "com.example.Recipe",
                        List.of(),
                        null,
                        null,
                        true,
                        true,
                        List.of());

        assertEquals(
                new PluginRunResult.Failed("Gradle rewriteDryRun did not start or timed out"),
                result);
    }

    @Test
    @DisplayName("run returns failed when apply fails after successful dry run")
    void runReturnsFailedWhenApplyFailsAfterSuccessfulDryRun() throws Exception {
        GradlePluginStrategy strategy =
                new GradlePluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_GRADLE_PLUGIN_VERSION) {
                    @Override
                    public @Nullable Integer execute(
                            Path projectDir,
                            List<String> command,
                            Duration timeout,
                            @Nullable StringBuilder output) {
                        if (command.contains("rewriteDryRun")) {
                            createDirectories(projectDir.resolve("build/reports/rewrite"));
                            writeText(
                                    projectDir.resolve("build/reports/rewrite/rewrite.patch"),
                                    """
                                    diff --git a/src/A.java b/src/A.java
                                    --- a/src/A.java
                                    +++ b/src/A.java
                                    @@ -1 +1 @@
                                    -class A {}
                                    +class A { }\
                                    """);
                            return 0;
                        }
                        return 2;
                    }
                };

        PluginRunResult result =
                strategy.run(
                        projectDir,
                        "com.example.Recipe",
                        List.of(),
                        null,
                        null,
                        false,
                        true,
                        List.of());

        assertEquals(new PluginRunResult.Failed("Gradle rewriteRun exited with 2"), result);
    }

    @Test
    @DisplayName("run forwards plugin JVM args via -Dorg.gradle.jvmargs")
    void runForwardsPluginJvmArgsViaDOrgGradleJvmargs() throws Exception {
        List<List<String>> commands = new ArrayList<>();
        GradlePluginStrategy strategy =
                new GradlePluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_GRADLE_PLUGIN_VERSION,
                        List.of("-Xmx2g", "-XX:+UseG1GC")) {
                    @Override
                    public @Nullable Integer execute(
                            Path projectDir,
                            List<String> command,
                            Duration timeout,
                            @Nullable StringBuilder output) {
                        commands.add(command);
                        return 0;
                    }
                };

        strategy.run(
                projectDir, "com.example.Recipe", List.of(), null, null, true, true, List.of());

        assertTrue(!commands.isEmpty(), "expected at least one command");
        for (List<String> command : commands) {
            assertTrue(
                    command.contains("-Dorg.gradle.jvmargs=-Xmx2g -XX:+UseG1GC"),
                    "expected joined org.gradle.jvmargs in " + command);
        }
    }

    @Test
    @DisplayName("run omits -Dorg.gradle.jvmargs when pluginJvmArgs empty")
    void runOmitsDOrgGradleJvmargsWhenPluginJvmArgsEmpty() throws Exception {
        List<List<String>> commands = new ArrayList<>();
        GradlePluginStrategy strategy =
                new GradlePluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_GRADLE_PLUGIN_VERSION) {
                    @Override
                    public @Nullable Integer execute(
                            Path projectDir,
                            List<String> command,
                            Duration timeout,
                            @Nullable StringBuilder output) {
                        commands.add(command);
                        return 0;
                    }
                };

        strategy.run(
                projectDir, "com.example.Recipe", List.of(), null, null, true, true, List.of());

        assertTrue(!commands.isEmpty(), "expected at least one command");
        for (List<String> command : commands) {
            assertTrue(
                    command.stream().noneMatch(it -> it.startsWith("-Dorg.gradle.jvmargs")),
                    "expected no org.gradle.jvmargs in " + command);
        }
    }

    @Test
    @DisplayName("run passes configured plugin timeout to execute")
    void runPassesConfiguredPluginTimeoutToExecute() throws Exception {
        Duration[] capturedTimeout = {null};
        Duration configuredTimeout = Duration.ofSeconds(42);
        GradlePluginStrategy strategy =
                new GradlePluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        configuredTimeout,
                        ToolConfigDefaults.REWRITE_GRADLE_PLUGIN_VERSION) {
                    @Override
                    public @Nullable Integer execute(
                            Path projectDir,
                            List<String> command,
                            Duration timeout,
                            @Nullable StringBuilder output) {
                        capturedTimeout[0] = timeout;
                        return null;
                    }
                };

        PluginRunResult result =
                strategy.run(
                        projectDir,
                        "com.example.Recipe",
                        List.of(),
                        null,
                        null,
                        true,
                        true,
                        List.of());

        assertEquals(configuredTimeout, capturedTimeout[0]);
        assertEquals(
                new PluginRunResult.Failed("Gradle rewriteDryRun did not start or timed out"),
                result);
    }

    private static void writeGradleDataTable(Path receiver, String timestamp, long seconds) {
        Path dataTableDir =
                createDirectories(
                        receiver.resolve("build/reports/rewrite/datatables/" + timestamp));
        writeText(
                dataTableDir.resolve("org.openrewrite.table.SourcesFileResults.csv"),
                "sourcePath,estimatedTimeSaving\nsrc/A.java," + seconds);
    }

    private static Path createDirectories(Path dir) {
        try {
            return Files.createDirectories(dir);
        } catch (IOException e) {
            throw Unchecked.rethrow(e);
        }
    }

    private static void writeText(Path path, String text) {
        try {
            Files.writeString(path, text);
        } catch (IOException e) {
            throw Unchecked.rethrow(e);
        }
    }

    private static String readText(Path path) throws IOException {
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    }

    private static int countMatches(Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        int count = 0;
        while (matcher.find()) {
            count++;
        }
        return count;
    }

    /** Kotlin's {@code Map.getValue}. */
    private static String getValue(Map<Path, String> map, Path key) {
        String value = map.get(key);
        if (value == null) {
            throw new NoSuchElementException("Key " + key + " is missing in the map.");
        }
        return value;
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
