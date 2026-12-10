package io.github.skhokhlov.rewriterunner.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.AetherContext;
import io.github.skhokhlov.rewriterunner.NoOpRunnerLogger;
import io.github.skhokhlov.rewriterunner.Unchecked;
import io.github.skhokhlov.rewriterunner.config.RepositoryConfig;
import io.github.skhokhlov.rewriterunner.config.ToolConfigDefaults;

import org.eclipse.aether.repository.RemoteRepository;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;

class MavenPluginStrategyTest {
    // These must match the documented user-property names on the rewrite-maven-plugin mojos
    // (https://openrewrite.github.io/rewrite-maven-plugin/dryRun-mojo.html). They are pinned as
    // literal strings here — *not* shared with production code — so a typo in the production
    // flag fails this test rather than silently being ignored by Maven and skipping rewrite:run.
    private static final String REPORT_OUTPUT_FLAG = "-DreportOutputDirectory=";
    private static final String RUN_PER_SUBMODULE_FLAG = "-Drewrite.runPerSubmodule=false";
    private static final String EXPORT_DATATABLES_FLAG = "-Drewrite.exportDatatables=true";

    private static @Nullable Path extractReportDir(List<String> command) {
        String flag =
                command.stream()
                        .filter(it -> it.startsWith(REPORT_OUTPUT_FLAG))
                        .findFirst()
                        .orElse(null);
        if (flag == null) {
            return null;
        }
        return Path.of(removePrefix(flag, REPORT_OUTPUT_FLAG));
    }

    private static void writeMavenDataTable(Path reportDir, String timestamp, long seconds) {
        Path dataTableDir = createDirectories(reportDir.resolve("datatables/" + timestamp));
        writeText(
                dataTableDir.resolve("org.openrewrite.table.SourcesFileResults.csv"),
                "sourcePath,estimatedTimeSaving\npom.xml," + seconds);
    }

    private Path projectDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("mps-");
        Files.writeString(projectDir.resolve("pom.xml"), "<project/>");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
    }

    // NOTE(java-port): Kotest registered one test per exit code via listOf(0, 1).forEach {
    // test(...) };
    // the invocation display name reproduces the Kotest test name.
    @ParameterizedTest(name = "repository credentials are private and temporary for Maven exit {0}")
    @ValueSource(ints = {0, 1})
    @DisplayName("repository credentials are private and temporary for Maven exit")
    void repositoryCredentialsArePrivateAndTemporaryForMavenExit(int exitCode) throws Exception {
        List<List<String>> commands = new ArrayList<>();
        List<Path> files = new ArrayList<>();
        MavenPluginStrategy strategy =
                new MavenPluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION) {
                    @Override
                    public @Nullable Integer execute(
                            Path projectDir, List<String> command, @Nullable StringBuilder output) {
                        commands.add(command);
                        Path file =
                                Path.of(
                                        substringAfter(
                                                single(
                                                        command,
                                                        it ->
                                                                it.startsWith(
                                                                        "-Drewrite.runner.repositories=")),
                                                '='));
                        files.add(file);
                        Properties properties = loadProperties(file);
                        assertEquals("private-user", properties.getProperty("repo.0.username"));
                        assertEquals("private-password", properties.getProperty("repo.0.password"));
                        assertEquals("1", properties.getProperty("count"));
                        try {
                            if (Files.getFileStore(file).supportsFileAttributeView("posix")) {
                                assertEquals(
                                        "rw-------",
                                        PosixFilePermissions.toString(
                                                Files.getPosixFilePermissions(file)));
                            }
                        } catch (IOException e) {
                            throw Unchecked.rethrow(e);
                        }
                        writeText(file.resolveSibling("repositories-ready"), "ready");
                        writeText(
                                Objects.requireNonNull(extractReportDir(command))
                                        .resolve("rewrite.patch"),
                                "diff --git a/pom.xml b/pom.xml\n"
                                        + "--- a/pom.xml\n"
                                        + "+++ b/pom.xml\n"
                                        + "@@ -1 +1 @@\n"
                                        + "-<project/>\n"
                                        + "+<project></project>\n");
                        return exitCode;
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
                        false,
                        List.of(
                                new RepositoryConfig(
                                        "https://example.com/repo",
                                        "private-user",
                                        "private-password")));
        if (exitCode == 0) {
            assertInstanceOf(PluginRunResult.Success.class, result);
            assertEquals(2, commands.size());
            assertEquals(files.get(0), files.get(1));
        } else {
            assertInstanceOf(PluginRunResult.Failed.class, result);
            assertEquals(1, commands.size());
        }
        assertTrue(
                commands.stream()
                        .flatMap(List::stream)
                        .noneMatch(it ->
                                it.contains("private-password") || it.contains("private-user")));
        assertTrue(
                files.stream().allMatch(it -> !Files.exists(it) && !Files.exists(it.getParent())));
    }

    @Test
    @DisplayName(
            "configured repositories fail closed when Maven does not load repository integration")
    void configuredRepositoriesFailClosedWhenMavenDoesNotLoadRepositoryIntegration()
            throws Exception {
        MavenPluginStrategy strategy =
                new MavenPluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION) {
                    @Override
                    public @Nullable Integer execute(
                            Path projectDir, List<String> command, @Nullable StringBuilder output) {
                        writeText(
                                Objects.requireNonNull(extractReportDir(command))
                                        .resolve("rewrite.patch"),
                                "diff --git a/pom.xml b/pom.xml\n"
                                        + "--- a/pom.xml\n"
                                        + "+++ b/pom.xml\n"
                                        + "@@ -1 +1 @@\n"
                                        + "-<project/>\n"
                                        + "+<project></project>\n");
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
                        false,
                        List.of(new RepositoryConfig("https://example.com/repo")));
        PluginRunResult.Failed failed = assertInstanceOf(PluginRunResult.Failed.class, result);
        assertTrue(failed.reason().contains("repository integration"));
    }

    @Test
    @DisplayName(
            "Maven repository identities survive reordered configuration and rotated credentials")
    void mavenRepositoryIdentitiesSurviveReorderedConfigurationAndRotatedCredentials()
            throws Exception {
        List<Path> directories =
                List.of(
                        PluginTempFiles.createPrivateTempDirectory("repo-identity-"),
                        PluginTempFiles.createPrivateTempDirectory("repo-identity-"));
        try {
            Map<String, String> first =
                    identities(
                            directories.get(0),
                            List.of(
                                    new RepositoryConfig(
                                            "https://example.com/a", "old-user", "old-password"),
                                    new RepositoryConfig("https://example.com/b")));
            Map<String, String> second =
                    identities(
                            directories.get(1),
                            List.of(
                                    new RepositoryConfig("https://example.com/b"),
                                    new RepositoryConfig(
                                            "https://example.com/a", "new-user", "new-password")));
            Map<String, String> runnerRepositories = new LinkedHashMap<>();
            for (RemoteRepository it :
                    AetherContext.build(
                                    directories.get(0).resolve("repository"),
                                    List.of(
                                            new RepositoryConfig("https://example.com/b"),
                                            new RepositoryConfig("https://example.com/a")),
                                    ToolConfigDefaults.ARTIFACT_RESOLVER_CONNECT_TIMEOUT,
                                    ToolConfigDefaults.ARTIFACT_RESOLVER_REQUEST_TIMEOUT,
                                    ToolConfigDefaults.ARTIFACT_DOWNLOAD_THREADS,
                                    List.of(),
                                    false,
                                    NoOpRunnerLogger.INSTANCE)
                            .getRemoteRepos()) {
                runnerRepositories.put(it.getUrl(), it.getId());
            }
            assertEquals(first, runnerRepositories);
            assertEquals(first, second);
            assertEquals(2, new HashSet<>(first.values()).size());
        } finally {
            directories.forEach(PluginTempFiles::deleteRecursively);
        }
    }

    private static Map<String, String> identities(Path directory, List<RepositoryConfig> repos)
            throws Exception {
        MavenRepositoryIntegration integration =
                new MavenRepositoryIntegration(directory, false, repos);
        Path config =
                Path.of(
                        substringAfter(
                                single(
                                        integration.getArguments(),
                                        it -> it.startsWith("-Drewrite.runner.repositories=")),
                                '='));
        Properties properties = loadProperties(config);
        Map<String, String> result = new LinkedHashMap<>();
        int count = Integer.parseInt(properties.getProperty("count"));
        for (int index = 0; index < count; index++) {
            String id = properties.getProperty("repo." + index + ".id");
            assertNotNull(id);
            result.put(properties.getProperty("repo." + index + ".url"), id);
        }
        return result;
    }

    @Test
    @DisplayName("credential redaction preserves missing recipe detection before apply")
    void credentialRedactionPreservesMissingRecipeDetectionBeforeApply() throws Exception {
        List<List<String>> commands = new ArrayList<>();
        MavenPluginStrategy strategy =
                new MavenPluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION) {
                    @Override
                    public @Nullable Integer execute(
                            Path projectDir, List<String> command, @Nullable StringBuilder output) {
                        commands.add(command);
                        Path config =
                                Path.of(
                                        substringAfter(
                                                single(
                                                        command,
                                                        it ->
                                                                it.startsWith(
                                                                        "-Drewrite.runner.repositories=")),
                                                '='));
                        writeText(config.resolveSibling("repositories-ready"), "ready");
                        writeText(
                                Objects.requireNonNull(extractReportDir(command))
                                        .resolve("rewrite.patch"),
                                "diff --git a/pom.xml b/pom.xml\n"
                                        + "--- a/pom.xml\n"
                                        + "+++ b/pom.xml\n"
                                        + "@@ -1 +1 @@\n"
                                        + "-<project/>\n"
                                        + "+<project></project>\n");
                        if (output != null) {
                            output.append("[ERROR] recipe 'com.example.Missing' does not exist.\n");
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
                        false,
                        List.of(
                                new RepositoryConfig(
                                        "https://example.com/repo", "recipe", "password")));
        PluginRunResult.Failed failed = assertInstanceOf(PluginRunResult.Failed.class, result);
        assertTrue(failed.reason().contains("com.example.Missing"));
        assertEquals(1, commands.size());
    }

    @Test
    @DisplayName(
            "existing Maven extension classpath is preserved by falling back without executing")
    void existingMavenExtensionClasspathIsPreservedByFallingBackWithoutExecuting()
            throws Exception {
        Files.writeString(
                Files.createDirectories(projectDir.resolve(".mvn")).resolve("jvm.config"),
                "-Dmaven.ext.class.path=/custom/extension.jar");
        MavenPluginStrategy strategy =
                new MavenPluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION) {
                    @Override
                    public @Nullable Integer execute(
                            Path projectDir, List<String> command, @Nullable StringBuilder output) {
                        throw new IllegalStateException(
                                "Maven must not run after repository setup fails");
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
                        List.of(new RepositoryConfig("https://example.com/repo")));
        PluginRunResult.Failed failed = assertInstanceOf(PluginRunResult.Failed.class, result);
        assertTrue(failed.reason().contains("Existing Maven extension classpath"));
        assertEquals(
                "-Dmaven.ext.class.path=/custom/extension.jar",
                readText(projectDir.resolve(".mvn/jvm.config")));
    }

    @Test
    @DisplayName("buildCommand includes active recipe, artifacts, and config location")
    void buildCommandIncludesActiveRecipeArtifactsAndConfigLocation() throws Exception {
        Path config = Files.createTempFile("rewrite", ".yml");
        Path reportDir = Files.createTempDirectory("report-");
        MavenPluginStrategy strategy =
                new MavenPluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION);

        List<String> command =
                strategy.buildCommand(
                        projectDir,
                        "dryRun",
                        "com.example.Recipe",
                        List.of("com.example:recipes:1.0.0", "com.example:more:2.0.0"),
                        config,
                        reportDir);

        assertEquals("mvn", first(command));
        assertTrue(
                command.stream()
                        .anyMatch(it ->
                                it.contains("rewrite-maven-plugin") && it.endsWith(":dryRun")));
        assertTrue(command.contains("-Drewrite.activeRecipes=com.example.Recipe"));
        assertTrue(command.contains(EXPORT_DATATABLES_FLAG));
        assertTrue(
                command.contains(
                        "-Drewrite.recipeArtifactCoordinates="
                                + "com.example:recipes:1.0.0,com.example:more:2.0.0"));
        assertTrue(command.contains("-Drewrite.configLocation=" + config.toAbsolutePath()));
    }

    @Test
    @DisplayName("buildCommand emits -Drewrite.exclusions when excludePaths non-empty")
    void buildCommandEmitsDRewriteExclusionsWhenExcludePathsNonEmpty() throws Exception {
        Path reportDir = Files.createTempDirectory("report-");
        MavenPluginStrategy strategy =
                new MavenPluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION);

        List<String> command =
                strategy.buildCommand(
                        projectDir,
                        "dryRun",
                        "com.example.Recipe",
                        List.of(),
                        null,
                        reportDir,
                        List.of("src/test/**"));

        assertTrue(command.contains("-Drewrite.exclusions=src/test/**"));
    }

    @Test
    @DisplayName("buildCommand emits -Drewrite.plainTextMasks when plainTextMasks non-empty")
    void buildCommandEmitsDRewritePlainTextMasksWhenPlainTextMasksNonEmpty() throws Exception {
        Path reportDir = Files.createTempDirectory("report-");
        MavenPluginStrategy strategy =
                new MavenPluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION);

        List<String> command =
                strategy.buildCommand(
                        projectDir,
                        "dryRun",
                        "com.example.Recipe",
                        List.of(),
                        null,
                        reportDir,
                        List.of(),
                        List.of("**/CODEOWNERS", "**/*.txt"));

        assertTrue(command.contains("-Drewrite.plainTextMasks=**/CODEOWNERS,**/*.txt"));
    }

    @Test
    @DisplayName("buildCommand omits -Drewrite.exclusions when excludePaths empty")
    void buildCommandOmitsDRewriteExclusionsWhenExcludePathsEmpty() throws Exception {
        Path reportDir = Files.createTempDirectory("report-");
        MavenPluginStrategy strategy =
                new MavenPluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION);

        List<String> command =
                strategy.buildCommand(
                        projectDir,
                        "dryRun",
                        "com.example.Recipe",
                        List.of(),
                        null,
                        reportDir,
                        List.of());

        assertTrue(command.stream().noneMatch(it -> it.startsWith("-Drewrite.exclusions")));
    }

    @Test
    @DisplayName("buildCommand omits -Drewrite.plainTextMasks when plainTextMasks empty")
    void buildCommandOmitsDRewritePlainTextMasksWhenPlainTextMasksEmpty() throws Exception {
        Path reportDir = Files.createTempDirectory("report-");
        MavenPluginStrategy strategy =
                new MavenPluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION);

        List<String> command =
                strategy.buildCommand(
                        projectDir,
                        "dryRun",
                        "com.example.Recipe",
                        List.of(),
                        null,
                        reportDir,
                        List.of(),
                        List.of());

        assertTrue(command.stream().noneMatch(it -> it.startsWith("-Drewrite.plainTextMasks")));
    }

    @Test
    @DisplayName("buildCommand joins multiple globs with comma")
    void buildCommandJoinsMultipleGlobsWithComma() throws Exception {
        Path reportDir = Files.createTempDirectory("report-");
        MavenPluginStrategy strategy =
                new MavenPluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION);

        List<String> command =
                strategy.buildCommand(
                        projectDir,
                        "dryRun",
                        "com.example.Recipe",
                        List.of(),
                        null,
                        reportDir,
                        List.of("**/generated/**", "**/*.md", "src/test/**"));

        assertTrue(command.contains("-Drewrite.exclusions=**/generated/**,**/*.md,src/test/**"));
    }

    @Test
    @DisplayName("buildCommand uses configured rewrite Maven plugin version")
    void buildCommandUsesConfiguredRewriteMavenPluginVersion() throws Exception {
        Path reportDir = Files.createTempDirectory("report-");
        MavenPluginStrategy strategy =
                new MavenPluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION);

        List<String> command =
                strategy.buildCommand(
                        projectDir, "dryRun", "com.example.Recipe", List.of(), null, reportDir);

        assertTrue(
                command.contains(
                        "org.openrewrite.maven:rewrite-maven-plugin:"
                                + ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION
                                + ":dryRun"));
    }

    @Test
    @DisplayName("buildCommand pins reportOutputDirectory to an absolute path")
    void buildCommandPinsReportOutputDirectoryToAnAbsolutePath() throws Exception {
        Path reportDir = Files.createTempDirectory("report-");
        MavenPluginStrategy strategy =
                new MavenPluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION);

        List<String> command =
                strategy.buildCommand(
                        projectDir, "dryRun", "com.example.Recipe", List.of(), null, reportDir);

        String flag =
                command.stream()
                        .filter(it -> it.startsWith(REPORT_OUTPUT_FLAG))
                        .findFirst()
                        .orElse(null);
        assertNotNull(flag, "expected " + REPORT_OUTPUT_FLAG + " in " + command);
        Path path = Path.of(removePrefix(flag, REPORT_OUTPUT_FLAG));
        assertTrue(path.isAbsolute(), "expected absolute path, got " + path);
        assertEquals(reportDir.toAbsolutePath(), path);
    }

    @Test
    @DisplayName("buildCommand pins runPerSubmodule=false to defend against user overrides")
    void buildCommandPinsRunPerSubmoduleFalseToDefendAgainstUserOverrides() throws Exception {
        Path reportDir = Files.createTempDirectory("report-");
        MavenPluginStrategy strategy =
                new MavenPluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION);

        List<String> command =
                strategy.buildCommand(
                        projectDir, "dryRun", "com.example.Recipe", List.of(), null, reportDir);

        assertTrue(
                command.contains(RUN_PER_SUBMODULE_FLAG),
                "expected " + RUN_PER_SUBMODULE_FLAG + " in " + command);
    }

    @Test
    @DisplayName("buildCommand enables data table export")
    void buildCommandEnablesDataTableExport() throws Exception {
        Path reportDir = Files.createTempDirectory("report-");
        MavenPluginStrategy strategy =
                new MavenPluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION);

        List<String> command =
                strategy.buildCommand(
                        projectDir, "dryRun", "com.example.Recipe", List.of(), null, reportDir);

        assertTrue(
                command.contains(EXPORT_DATATABLES_FLAG),
                "expected " + EXPORT_DATATABLES_FLAG + " in " + command);
    }

    @Test
    @DisplayName("buildEnv returns empty map when no plugin JVM args configured")
    void buildEnvReturnsEmptyMapWhenNoPluginJvmArgsConfigured() throws Exception {
        MavenPluginStrategy strategy =
                new MavenPluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION);

        assertTrue(strategy.buildEnv("-Xms1g").isEmpty());
    }

    @Test
    @DisplayName("buildEnv appends plugin JVM args after existing MAVEN_OPTS so ours wins")
    void buildEnvAppendsPluginJvmArgsAfterExistingMavenOptsSoOursWins() throws Exception {
        MavenPluginStrategy strategy =
                new MavenPluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION,
                        List.of("-Xmx2g", "-XX:+UseG1GC"));

        assertEquals(
                Map.of("MAVEN_OPTS", "-Xms1g -Xmx1g -Xmx2g -XX:+UseG1GC"),
                strategy.buildEnv("-Xms1g -Xmx1g"));
    }

    @Test
    @DisplayName("buildEnv uses plugin JVM args alone when MAVEN_OPTS unset")
    void buildEnvUsesPluginJvmArgsAloneWhenMavenOptsUnset() throws Exception {
        MavenPluginStrategy strategy =
                new MavenPluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION,
                        List.of("-Xmx2g"));

        assertEquals(Map.of("MAVEN_OPTS", "-Xmx2g"), strategy.buildEnv(null));
        assertEquals(Map.of("MAVEN_OPTS", "-Xmx2g"), strategy.buildEnv("   "));
    }

    @Test
    @DisplayName("run returns failed when dry run command exits non-zero")
    void runReturnsFailedWhenDryRunCommandExitsNonZero() throws Exception {
        MavenPluginStrategy strategy =
                new MavenPluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION) {
                    @Override
                    public @Nullable Integer execute(
                            Path projectDir, List<String> command, @Nullable StringBuilder output) {
                        return 1;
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

        assertInstanceOf(PluginRunResult.Failed.class, result);
    }

    @Test
    @DisplayName("run picks up patch written to the configured reportOutputDirectory")
    void runPicksUpPatchWrittenToTheConfiguredReportOutputDirectory() throws Exception {
        List<List<String>> commands = new ArrayList<>();
        MavenPluginStrategy strategy =
                new MavenPluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION) {
                    @Override
                    public @Nullable Integer execute(
                            Path projectDir, List<String> command, @Nullable StringBuilder output) {
                        commands.add(command);
                        Path reportDir = Objects.requireNonNull(extractReportDir(command));
                        writeText(
                                reportDir.resolve("rewrite.patch"),
                                """
                                diff --git a/pom.xml b/pom.xml
                                --- a/pom.xml
                                +++ b/pom.xml
                                @@ -1 +1 @@
                                -<project/>
                                +<project></project>\
                                """);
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
        assertEquals(1, commands.size());
        assertEquals(List.of(), success.changedFiles());
        assertEquals(Set.of(Path.of("pom.xml")), success.diffs().keySet());
    }

    @Test
    @DisplayName("run reads estimated time saved from exported data tables")
    void runReadsEstimatedTimeSavedFromExportedDataTables() throws Exception {
        MavenPluginStrategy strategy =
                new MavenPluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION) {
                    @Override
                    public @Nullable Integer execute(
                            Path projectDir, List<String> command, @Nullable StringBuilder output) {
                        Path reportDir = Objects.requireNonNull(extractReportDir(command));
                        writeText(
                                reportDir.resolve("rewrite.patch"),
                                """
                                diff --git a/pom.xml b/pom.xml
                                --- a/pom.xml
                                +++ b/pom.xml
                                @@ -1 +1 @@
                                -<project/>
                                +<project></project>\
                                """);
                        writeMavenDataTable(reportDir, "2024-01-01T00-00-00Z", 75);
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
        assertEquals(Duration.ofSeconds(75), success.estimatedTimeSaved());
    }

    @Test
    @DisplayName("run reads Maven plugin data tables from target rewrite directory")
    void runReadsMavenPluginDataTablesFromTargetRewriteDirectory() throws Exception {
        MavenPluginStrategy strategy =
                new MavenPluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION) {
                    @Override
                    public @Nullable Integer execute(
                            Path projectDir, List<String> command, @Nullable StringBuilder output) {
                        Path reportDir = Objects.requireNonNull(extractReportDir(command));
                        writeText(
                                reportDir.resolve("rewrite.patch"),
                                """
                                diff --git a/pom.xml b/pom.xml
                                --- a/pom.xml
                                +++ b/pom.xml
                                @@ -1 +1 @@
                                -<project/>
                                +<project></project>\
                                """);
                        writeMavenDataTable(
                                projectDir.resolve("target/rewrite"), "2024-01-01T00-00-00Z", 95);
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
        assertEquals(Duration.ofSeconds(95), success.estimatedTimeSaved());
    }

    @Test
    @DisplayName("run falls back to Maven plugin estimate output when data table is absent")
    void runFallsBackToMavenPluginEstimateOutputWhenDataTableIsAbsent() throws Exception {
        MavenPluginStrategy strategy =
                new MavenPluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION) {
                    @Override
                    public @Nullable Integer execute(
                            Path projectDir, List<String> command, @Nullable StringBuilder output) {
                        Path reportDir = Objects.requireNonNull(extractReportDir(command));
                        writeText(
                                reportDir.resolve("rewrite.patch"),
                                """
                                diff --git a/pom.xml b/pom.xml
                                --- a/pom.xml
                                +++ b/pom.xml
                                @@ -1 +1 @@
                                -<project/>
                                +<project></project>\
                                """);
                        if (output != null) {
                            output.append("[WARNING] Estimate time saved: 5m\n");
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
    @DisplayName("run aggregates diffs across submodules from a single patch file")
    void runAggregatesDiffsAcrossSubmodulesFromASinglePatchFile() throws Exception {
        // Multi-module: parent declares modules, but the plugin (with runPerSubmodule=false)
        // emits one aggregated patch at the configured reportOutputDirectory.
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.example</groupId>
                  <artifactId>root</artifactId>
                  <version>1.0.0</version>
                  <packaging>pom</packaging>
                  <modules>
                    <module>module-a</module>
                    <module>module-b</module>
                  </modules>
                </project>\
                """);

        MavenPluginStrategy strategy =
                new MavenPluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION) {
                    @Override
                    public @Nullable Integer execute(
                            Path projectDir, List<String> command, @Nullable StringBuilder output) {
                        if (command.stream().anyMatch(it -> it.endsWith(":dryRun"))) {
                            Path reportDir = Objects.requireNonNull(extractReportDir(command));
                            writeText(
                                    reportDir.resolve("rewrite.patch"),
                                    """
                                    diff --git a/module-a/src/main/java/A.java b/module-a/src/main/java/A.java
                                    --- a/module-a/src/main/java/A.java
                                    +++ b/module-a/src/main/java/A.java
                                    @@ -1 +1 @@
                                    -class A {}
                                    +class A { }
                                    diff --git a/module-b/src/main/java/B.java b/module-b/src/main/java/B.java
                                    --- a/module-b/src/main/java/B.java
                                    +++ b/module-b/src/main/java/B.java
                                    @@ -1 +1 @@
                                    -class B {}
                                    +class B { }\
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
                Set.of(
                        Path.of("module-a/src/main/java/A.java"),
                        Path.of("module-b/src/main/java/B.java")),
                success.diffs().keySet());
    }

    @Test
    @DisplayName("run surfaces submodule pom.xml diffs in the aggregated patch")
    void runSurfacesSubmodulePomXmlDiffsInTheAggregatedPatch() throws Exception {
        // Pins that aggregated mode (runPerSubmodule=false) covers dependency-style recipe
        // changes to submodule POMs, not just sources.
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.example</groupId>
                  <artifactId>root</artifactId>
                  <version>1.0.0</version>
                  <packaging>pom</packaging>
                  <modules>
                    <module>module-a</module>
                    <module>module-b</module>
                  </modules>
                </project>\
                """);

        MavenPluginStrategy strategy =
                new MavenPluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION) {
                    @Override
                    public @Nullable Integer execute(
                            Path projectDir, List<String> command, @Nullable StringBuilder output) {
                        if (command.stream().anyMatch(it -> it.endsWith(":dryRun"))) {
                            Path reportDir = Objects.requireNonNull(extractReportDir(command));
                            writeText(
                                    reportDir.resolve("rewrite.patch"),
                                    """
                                    diff --git a/module-a/pom.xml b/module-a/pom.xml
                                    --- a/module-a/pom.xml
                                    +++ b/module-a/pom.xml
                                    @@ -1 +1 @@
                                    -<project/>
                                    +<project></project>
                                    diff --git a/module-b/pom.xml b/module-b/pom.xml
                                    --- a/module-b/pom.xml
                                    +++ b/module-b/pom.xml
                                    @@ -1 +1 @@
                                    -<project/>
                                    +<project></project>\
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
                Set.of(Path.of("module-a/pom.xml"), Path.of("module-b/pom.xml")),
                success.diffs().keySet());
    }

    @Test
    @DisplayName("run returns NoChanges when the report directory contains no patch")
    void runReturnsNoChangesWhenTheReportDirectoryContainsNoPatch() throws Exception {
        MavenPluginStrategy strategy =
                new MavenPluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION) {
                    @Override
                    public @Nullable Integer execute(
                            Path projectDir, List<String> command, @Nullable StringBuilder output) {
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

        assertInstanceOf(PluginRunResult.NoChanges.class, result);
    }

    @Test
    @DisplayName("run deletes the temp report directory after success")
    void runDeletesTheTempReportDirectoryAfterSuccess() throws Exception {
        List<Path> capturedReportDirs = new ArrayList<>();
        MavenPluginStrategy strategy =
                new MavenPluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION) {
                    @Override
                    public @Nullable Integer execute(
                            Path projectDir, List<String> command, @Nullable StringBuilder output) {
                        Path reportDir = extractReportDir(command);
                        if (reportDir != null) {
                            capturedReportDirs.add(reportDir);
                        }
                        return 0;
                    }
                };

        strategy.run(
                projectDir, "com.example.Recipe", List.of(), null, null, true, true, List.of());

        assertTrue(!capturedReportDirs.isEmpty(), "expected at least one report dir captured");
        for (Path dir : capturedReportDirs) {
            assertTrue(!Files.exists(dir), "expected temp report dir " + dir + " to be cleaned up");
        }
    }

    @Test
    @DisplayName("run deletes the temp report directory after failure")
    void runDeletesTheTempReportDirectoryAfterFailure() throws Exception {
        List<Path> capturedReportDirs = new ArrayList<>();
        MavenPluginStrategy strategy =
                new MavenPluginStrategy(
                        NoOpRunnerLogger.INSTANCE,
                        ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                        ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION) {
                    @Override
                    public @Nullable Integer execute(
                            Path projectDir, List<String> command, @Nullable StringBuilder output) {
                        Path reportDir = extractReportDir(command);
                        if (reportDir != null) {
                            capturedReportDirs.add(reportDir);
                        }
                        return 1;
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

        assertInstanceOf(PluginRunResult.Failed.class, result);
        assertTrue(!capturedReportDirs.isEmpty(), "expected at least one report dir captured");
        for (Path dir : capturedReportDirs) {
            assertTrue(!Files.exists(dir), "expected temp report dir " + dir + " to be cleaned up");
        }
    }

    /** Kotlin's {@code Iterable.single(predicate)}. */
    private static <T> T single(List<T> list, Predicate<T> predicate) {
        List<T> matches = list.stream().filter(predicate).toList();
        if (matches.isEmpty()) {
            throw new NoSuchElementException(
                    "Collection contains no element matching the predicate.");
        }
        if (matches.size() > 1) {
            throw new IllegalArgumentException(
                    "Collection contains more than one matching element.");
        }
        return matches.get(0);
    }

    /** Kotlin's {@code List.first()}. */
    private static <T> T first(List<T> list) {
        if (list.isEmpty()) {
            throw new NoSuchElementException("List is empty.");
        }
        return list.get(0);
    }

    /** Kotlin's {@code String.substringAfter(Char)}. */
    private static String substringAfter(String s, char delimiter) {
        int index = s.indexOf(delimiter);
        return index < 0 ? s : s.substring(index + 1);
    }

    /** Kotlin's {@code String.removePrefix(String)}. */
    private static String removePrefix(String s, String prefix) {
        return s.startsWith(prefix) ? s.substring(prefix.length()) : s;
    }

    private static Properties loadProperties(Path file) {
        Properties properties = new Properties();
        try (InputStream input = Files.newInputStream(file)) {
            properties.load(input);
        } catch (IOException e) {
            throw Unchecked.rethrow(e);
        }
        return properties;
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
