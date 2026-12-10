package io.github.skhokhlov.rewriterunner.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.ExecutionMode;
import io.github.skhokhlov.rewriterunner.NoOpRunnerLogger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

class ToolConfigTest {
    private Path tempDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        tempDir = Files.createTempDirectory("toolconfig-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(tempDir);
    }

    // ─── Load from file ────────────────────────────────────────────────────────

    @Test
    @DisplayName("loads repository list from yaml")
    void loadsRepositoryListFromYaml() throws Exception {
        Path configFile = tempDir.resolve("runner.yml");
        Files.writeString(
                configFile,
                """
                artifactRepositories:
                  - url: https://repo.example.com/maven
                  - url: https://mirror.example.com/maven\
                """);

        ToolConfig config = ToolConfig.load(configFile, NoOpRunnerLogger.INSTANCE);
        assertEquals(2, config.artifactRepositories().size());
        assertEquals("https://repo.example.com/maven", config.artifactRepositories().get(0).url());
        assertEquals(
                "https://mirror.example.com/maven", config.artifactRepositories().get(1).url());
    }

    @Test
    @DisplayName("loads cacheDir from yaml")
    void loadsCacheDirFromYaml() throws Exception {
        Path configFile = tempDir.resolve("runner.yml");
        Files.writeString(configFile, "cacheDir: /custom/cache");

        ToolConfig config = ToolConfig.load(configFile, NoOpRunnerLogger.INSTANCE);
        assertEquals("/custom/cache", config.cacheDir());
    }

    @Test
    @DisplayName("loads parse config from yaml")
    void loadsParseConfigFromYaml() throws Exception {
        Path configFile = tempDir.resolve("runner.yml");
        Files.writeString(
                configFile,
                """
                parse:
                  excludePaths: ["**/generated/**", "**/*.md"]
                  plainTextMasks: ["**/CODEOWNERS", "**/*.txt"]\
                """);

        ToolConfig config = ToolConfig.load(configFile, NoOpRunnerLogger.INSTANCE);
        assertEquals(List.of("**/generated/**", "**/*.md"), config.parse().excludePaths());
        assertEquals(List.of("**/CODEOWNERS", "**/*.txt"), config.parse().plainTextMasks());
    }

    @Test
    @DisplayName("plain text mask CLI override replaces YAML config")
    void plainTextMaskCliOverrideReplacesYamlConfig() throws Exception {
        ToolConfig config =
                new ToolConfig(NoOpRunnerLogger.INSTANCE)
                        .withParse(new ParseConfig().withPlainTextMasks(List.of("**/CODEOWNERS")));

        List<String> resolved = config.resolvedPlainTextMasks(List.of("**/OWNERS"));

        assertEquals(List.of("**/OWNERS"), resolved);
    }

    @Test
    @DisplayName("plain text masks fall back to YAML config when CLI override empty")
    void plainTextMasksFallBackToYamlConfigWhenCliOverrideEmpty() throws Exception {
        ToolConfig config =
                new ToolConfig(NoOpRunnerLogger.INSTANCE)
                        .withParse(new ParseConfig().withPlainTextMasks(List.of("**/CODEOWNERS")));

        List<String> resolved = config.resolvedPlainTextMasks(List.of());

        assertEquals(List.of("**/CODEOWNERS"), resolved);
    }

    @Test
    @DisplayName("plain text masks fall back to upstream defaults when CLI and YAML are empty")
    void plainTextMasksFallBackToUpstreamDefaultsWhenCliAndYamlAreEmpty() throws Exception {
        ToolConfig config = new ToolConfig(NoOpRunnerLogger.INSTANCE);

        List<String> resolved = config.resolvedPlainTextMasks(List.of());

        assertEquals(ToolConfigDefaults.DEFAULT_PLAIN_TEXT_MASKS, resolved);
    }

    @Test
    @DisplayName("default plain text masks match upstream plugin defaults")
    void defaultPlainTextMasksMatchUpstreamPluginDefaults() throws Exception {
        assertEquals(
                List.of(
                        "**/.gitattributes",
                        "**/.gitignore",
                        "**/.java-version",
                        "**/.sdkmanrc",
                        "**/[mM]akefile",
                        "**/*.adoc",
                        "**/*.aj",
                        "**/*.bash",
                        "**/*.bat",
                        "**/*.config",
                        "**/*.css",
                        "**/*.env",
                        "**/*.htm*",
                        "**/*.jelly",
                        "**/*.jsp",
                        "**/*.ksh",
                        "**/*.lock",
                        "**/*.md",
                        "**/*.mf",
                        "**/*.qute.java",
                        "**/*.sh",
                        "**/*.sql",
                        "**/*.svg",
                        "**/*.tsx",
                        "**/*.txt",
                        "**/CODEOWNERS",
                        "**/Dockerfile*",
                        "**/gradlew",
                        "**/lombok.config",
                        "**/META-INF/services/**",
                        "**/META-INF/spring.factories",
                        "**/META-INF/spring/**",
                        "**/mvnw"),
                ToolConfigDefaults.DEFAULT_PLAIN_TEXT_MASKS);
    }

    @Test
    @DisplayName("ignores unknown legacy parse fields without error")
    void ignoresUnknownLegacyParseFieldsWithoutError() throws Exception {
        Path configFile = tempDir.resolve("runner.yml");
        Files.writeString(
                configFile,
                """
                parse:
                  includeExtensions: [".java"]
                  excludeExtensions: [".xml"]
                  excludePaths: ["**/generated/**"]\
                """);

        ToolConfig config = ToolConfig.load(configFile, NoOpRunnerLogger.INSTANCE);
        assertEquals(List.of("**/generated/**"), config.parse().excludePaths());
    }

    @Test
    @DisplayName("returns default config when file does not exist")
    void returnsDefaultConfigWhenFileDoesNotExist() throws Exception {
        ToolConfig config =
                ToolConfig.load(tempDir.resolve("nonexistent.yml"), NoOpRunnerLogger.INSTANCE);
        assertTrue(config.artifactRepositories().isEmpty());
        assertEquals("~/.rewriterunner/cache", config.cacheDir());
    }

    @Test
    @DisplayName("returns default config when null path passed")
    void returnsDefaultConfigWhenNullPathPassed() throws Exception {
        ToolConfig config = ToolConfig.load(null, NoOpRunnerLogger.INSTANCE);
        assertTrue(config.artifactRepositories().isEmpty());
    }

    @Test
    @DisplayName("constructor defaults come from ToolConfigDefaults")
    void constructorDefaultsComeFromToolConfigDefaults() throws Exception {
        ToolConfig config = new ToolConfig();
        assertEquals(ToolConfigDefaults.CACHE_DIR, config.cacheDir());
        assertEquals(ToolConfigDefaults.INCLUDE_MAVEN_CENTRAL, config.includeMavenCentral());
        assertEquals(
                ToolConfigDefaults.ARTIFACT_DOWNLOAD_THREADS, config.artifactDownloadThreads());
        assertEquals(ToolConfigDefaults.SUBPROCESS_RUN_TIMEOUT, config.subprocessRunTimeout());
        assertEquals(ToolConfigDefaults.PLUGIN_RUN_TIMEOUT, config.pluginRunTimeout());
        assertEquals(
                ToolConfigDefaults.REWRITE_GRADLE_PLUGIN_VERSION,
                config.rewriteGradlePluginVersion());
        assertEquals(
                ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION,
                config.rewriteMavenPluginVersion());
        assertEquals(
                ToolConfigDefaults.ARTIFACT_RESOLVER_CONNECT_TIMEOUT,
                config.artifactResolverConnectTimeout());
        assertEquals(
                ToolConfigDefaults.ARTIFACT_RESOLVER_REQUEST_TIMEOUT,
                config.artifactResolverRequestTimeout());
        assertEquals(ExecutionMode.FORKED, config.execution().mode());
        assertTrue(config.execution().executorJvmArgs().isEmpty());
        assertTrue(config.execution().plugin().jvmArgs().isEmpty());
        assertTrue(config.execution().lstWorker().jvmArgs().isEmpty());
    }

    @Test
    @DisplayName("loads nested execution configuration from yaml")
    void loadsNestedExecutionConfigurationFromYaml() throws Exception {
        Path configFile = tempDir.resolve("runner.yml");
        Files.writeString(
                configFile,
                """
                execution:
                  mode: in-process
                  executorJvmArgs: ["-Xmx4g"]
                  plugin:
                    jvmArgs: ["-XX:+UseG1GC"]
                  lstWorker:
                    jvmArgs: ["-XX:+HeapDumpOnOutOfMemoryError"]
                    timeout: 30m\
                """);

        ToolConfig config = ToolConfig.load(configFile, NoOpRunnerLogger.INSTANCE);

        assertEquals(ExecutionMode.IN_PROCESS, config.execution().mode());
        assertEquals(List.of("-Xmx4g"), config.execution().executorJvmArgs());
        assertEquals(List.of("-XX:+UseG1GC"), config.execution().plugin().jvmArgs());
        assertEquals(
                List.of("-XX:+HeapDumpOnOutOfMemoryError"),
                config.execution().lstWorker().jvmArgs());
        assertEquals(Duration.ofMinutes(30), config.execution().lstWorker().timeout());
    }

    @Test
    @DisplayName("rejects removed pluginJvmArgs field with migration message")
    void rejectsRemovedPluginJvmArgsFieldWithMigrationMessage() throws Exception {
        Path configFile = tempDir.resolve("runner.yml");
        Files.writeString(configFile, "pluginJvmArgs: [\"-Xmx4g\"]");

        IllegalArgumentException error =
                assertThrows(
                        IllegalArgumentException.class,
                        () -> ToolConfig.load(configFile, NoOpRunnerLogger.INSTANCE));

        assertTrue(Objects.requireNonNull(error.getMessage()).contains("execution.plugin.jvmArgs"));
    }

    @Test
    @DisplayName("ignores unknown yaml fields without error")
    void ignoresUnknownYamlFieldsWithoutError() throws Exception {
        Path configFile = tempDir.resolve("runner.yml");
        Files.writeString(
                configFile,
                """
                unknownField: someValue
                cacheDir: /my/cache\
                """);
        ToolConfig config = ToolConfig.load(configFile, NoOpRunnerLogger.INSTANCE);
        assertEquals("/my/cache", config.cacheDir());
    }

    // ─── Env var interpolation ────────────────────────────────────────────────

    @Test
    @DisplayName("interpolates env var in repository username")
    void interpolatesEnvVarInRepositoryUsername() throws Exception {
        String user = System.getenv("USER");
        if (user == null || user.isEmpty()) {
            return;
        }
        Path configFile = tempDir.resolve("runner.yml");
        Files.writeString(
                configFile,
                """
                artifactRepositories:
                  - url: https://repo.example.com
                    username: ${USER}
                    password: secret\
                """);
        ToolConfig config = ToolConfig.load(configFile, NoOpRunnerLogger.INSTANCE);
        List<RepositoryConfig> resolved = config.resolvedArtifactRepositories();
        // USER env var is usually set on Unix; check it was substituted (not kept as literal)
        String username = resolved.get(0).username();
        assertNotNull(username);
        assertTrue(
                !Objects.requireNonNull(username).contains("${"),
                "Env var placeholder should be replaced");
    }

    @Test
    @DisplayName("leaves unresolved env var placeholder when env var not set")
    void leavesUnresolvedEnvVarPlaceholderWhenEnvVarNotSet() throws Exception {
        Path configFile = tempDir.resolve("runner.yml");
        Files.writeString(
                configFile,
                """
                artifactRepositories:
                  - url: https://repo.example.com
                    password: ${DEFINITELY_NOT_SET_XYZ_12345}\
                """);
        ToolConfig config = ToolConfig.load(configFile, NoOpRunnerLogger.INSTANCE);
        List<RepositoryConfig> resolved = config.resolvedArtifactRepositories();
        // When env var is not set, the placeholder is preserved as-is
        assertEquals("${DEFINITELY_NOT_SET_XYZ_12345}", resolved.get(0).password());
    }

    // ─── resolvedCacheDir ─────────────────────────────────────────────────────

    @Test
    @DisplayName("resolvedCacheDir expands tilde to user home")
    void resolvedCacheDirExpandsTildeToUserHome() throws Exception {
        ToolConfig config =
                new ToolConfig(NoOpRunnerLogger.INSTANCE).withCacheDir("~/.rewriterunner/cache");
        Path resolved = config.resolvedCacheDir();
        String home = System.getProperty("user.home");
        assertTrue(
                resolved.toString().startsWith(home),
                "Tilde should be expanded to user home dir. Got: " + resolved);
        assertTrue(
                resolved.toString().contains(".rewriterunner"),
                "Should contain .rewriterunner path component");
    }

    @Test
    @DisplayName("resolvedCacheDir returns absolute path unchanged")
    void resolvedCacheDirReturnsAbsolutePathUnchanged() throws Exception {
        ToolConfig config =
                new ToolConfig(NoOpRunnerLogger.INSTANCE).withCacheDir("/absolute/path/to/cache");
        assertEquals(Path.of("/absolute/path/to/cache"), config.resolvedCacheDir());
    }

    // ─── Repository auth ──────────────────────────────────────────────────────

    @Test
    @DisplayName("repository with username and password is loaded")
    void repositoryWithUsernameAndPasswordIsLoaded() throws Exception {
        Path configFile = tempDir.resolve("runner.yml");
        Files.writeString(
                configFile,
                """
                artifactRepositories:
                  - url: https://private.repo.com/maven
                    username: alice
                    password: secret123\
                """);
        ToolConfig config = ToolConfig.load(configFile, NoOpRunnerLogger.INSTANCE);
        assertEquals("alice", config.artifactRepositories().get(0).username());
        assertEquals("secret123", config.artifactRepositories().get(0).password());
    }

    // ─── includeMavenCentral ──────────────────────────────────────────────────

    @Test
    @DisplayName("includeMavenCentral defaults to true when not specified")
    void includeMavenCentralDefaultsToTrueWhenNotSpecified() throws Exception {
        ToolConfig config = new ToolConfig(NoOpRunnerLogger.INSTANCE);
        assertEquals(true, config.includeMavenCentral());
    }

    @Test
    @DisplayName("loads includeMavenCentral: false from yaml")
    void loadsIncludeMavenCentralFalseFromYaml() throws Exception {
        Path configFile = tempDir.resolve("runner.yml");
        Files.writeString(configFile, "includeMavenCentral: false");
        ToolConfig config = ToolConfig.load(configFile, NoOpRunnerLogger.INSTANCE);
        assertEquals(false, config.includeMavenCentral());
    }

    // ─── downloadThreads ──────────────────────────────────────────────────────

    @Test
    @DisplayName("downloadThreads defaults to 5 when not specified")
    void downloadThreadsDefaultsTo5WhenNotSpecified() throws Exception {
        ToolConfig config = new ToolConfig(NoOpRunnerLogger.INSTANCE);
        assertEquals(5, config.artifactDownloadThreads());
    }

    @Test
    @DisplayName("loads downloadThreads from yaml")
    void loadsDownloadThreadsFromYaml() throws Exception {
        Path configFile = tempDir.resolve("runner.yml");
        Files.writeString(configFile, "artifactDownloadThreads: 8");
        ToolConfig config = ToolConfig.load(configFile, NoOpRunnerLogger.INSTANCE);
        assertEquals(8, config.artifactDownloadThreads());
    }

    // ─── Timeouts ─────────────────────────────────────────────────────────────

    @Test
    @DisplayName("timeout settings default to central execution defaults")
    void timeoutSettingsDefaultToCentralExecutionDefaults() throws Exception {
        ToolConfig config = new ToolConfig(NoOpRunnerLogger.INSTANCE);
        assertEquals(ToolConfigDefaults.SUBPROCESS_RUN_TIMEOUT, config.subprocessRunTimeout());
        assertEquals(ToolConfigDefaults.PLUGIN_RUN_TIMEOUT, config.pluginRunTimeout());
        assertEquals(
                ToolConfigDefaults.ARTIFACT_RESOLVER_CONNECT_TIMEOUT,
                config.artifactResolverConnectTimeout());
        assertEquals(
                ToolConfigDefaults.ARTIFACT_RESOLVER_REQUEST_TIMEOUT,
                config.artifactResolverRequestTimeout());
    }

    @Test
    @DisplayName("loads human unit timeout settings from yaml")
    void loadsHumanUnitTimeoutSettingsFromYaml() throws Exception {
        Path configFile = tempDir.resolve("runner.yml");
        Files.writeString(
                configFile,
                """
                subprocessRunTimeout: 45s
                pluginRunTimeout: 15m
                artifactResolverConnectTimeout: 10000ms
                artifactResolverRequestTimeout: 20s\
                """);
        ToolConfig config = ToolConfig.load(configFile, NoOpRunnerLogger.INSTANCE);
        assertEquals(Duration.ofSeconds(45), config.subprocessRunTimeout());
        assertEquals(Duration.ofMinutes(15), config.pluginRunTimeout());
        assertEquals(Duration.ofMillis(10_000), config.artifactResolverConnectTimeout());
        assertEquals(Duration.ofSeconds(20), config.artifactResolverRequestTimeout());
    }

    @Test
    @DisplayName("loads ISO-8601 timeout settings from yaml")
    void loadsIso8601TimeoutSettingsFromYaml() throws Exception {
        Path configFile = tempDir.resolve("runner.yml");
        Files.writeString(
                configFile,
                """
                subprocessRunTimeout: PT2M
                pluginRunTimeout: PT10M
                artifactResolverConnectTimeout: PT30S
                artifactResolverRequestTimeout: PT1M\
                """);
        ToolConfig config = ToolConfig.load(configFile, NoOpRunnerLogger.INSTANCE);
        assertEquals(Duration.ofMinutes(2), config.subprocessRunTimeout());
        assertEquals(Duration.ofMinutes(10), config.pluginRunTimeout());
        assertEquals(Duration.ofSeconds(30), config.artifactResolverConnectTimeout());
        assertEquals(Duration.ofMinutes(1), config.artifactResolverRequestTimeout());
    }

    @Test
    @DisplayName("bare numeric timeout values are rejected")
    void bareNumericTimeoutValuesAreRejected() throws Exception {
        Path configFile = tempDir.resolve("runner.yml");
        Files.writeString(configFile, "subprocessRunTimeout: 120");

        IllegalArgumentException error =
                assertThrows(
                        IllegalArgumentException.class,
                        () -> ToolConfig.load(configFile, NoOpRunnerLogger.INSTANCE));
        assertTrue(
                Objects.requireNonNullElse(error.getMessage(), "")
                        .contains("subprocessRunTimeout"));
        assertTrue(Objects.requireNonNullElse(error.getMessage(), "").contains("unit"));
    }

    // ─── OpenRewrite plugin versions ─────────────────────────────────────────

    @Test
    @DisplayName("rewrite plugin versions default to central constants")
    void rewritePluginVersionsDefaultToCentralConstants() throws Exception {
        ToolConfig config = new ToolConfig(NoOpRunnerLogger.INSTANCE);
        assertEquals(
                ToolConfigDefaults.REWRITE_GRADLE_PLUGIN_VERSION,
                config.rewriteGradlePluginVersion());
        assertEquals(
                ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION,
                config.rewriteMavenPluginVersion());
    }

    @Test
    @DisplayName("loads rewrite plugin versions from yaml")
    void loadsRewritePluginVersionsFromYaml() throws Exception {
        Path configFile = tempDir.resolve("runner.yml");
        Files.writeString(
                configFile,
                """
                rewriteGradlePluginVersion: 7.20.0
                rewriteMavenPluginVersion: 6.23.0\
                """);

        ToolConfig config = ToolConfig.load(configFile, NoOpRunnerLogger.INSTANCE);
        assertEquals("7.20.0", config.rewriteGradlePluginVersion());
        assertEquals("6.23.0", config.rewriteMavenPluginVersion());
    }

    @Test
    @DisplayName("repository without credentials has null username and password")
    void repositoryWithoutCredentialsHasNullUsernameAndPassword() throws Exception {
        Path configFile = tempDir.resolve("runner.yml");
        Files.writeString(
                configFile,
                """
                artifactRepositories:
                  - url: https://public.repo.com/maven\
                """);
        ToolConfig config = ToolConfig.load(configFile, NoOpRunnerLogger.INSTANCE);
        assertEquals(null, config.artifactRepositories().get(0).username());
        assertEquals(null, config.artifactRepositories().get(0).password());
    }

    private static boolean deleteRecursively(Path root) {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return true;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            boolean ok = true;
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    ok = false;
                }
            }
            return ok;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }
}
