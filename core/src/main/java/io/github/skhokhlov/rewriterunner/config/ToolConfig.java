package io.github.skhokhlov.rewriterunner.config;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import io.github.skhokhlov.rewriterunner.ExecutionMode;
import io.github.skhokhlov.rewriterunner.NoOpRunnerLogger;
import io.github.skhokhlov.rewriterunner.RunnerLogger;
import io.github.skhokhlov.rewriterunner.Unchecked;

import org.jspecify.annotations.Nullable;

import tools.jackson.databind.module.SimpleModule;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Top-level tool configuration, typically loaded from {@code rewriterunner.yml}.
 *
 * <p>Supports environment variable interpolation ({@code ${VAR_NAME}}) and tilde expansion in all
 * string fields. Loaded via {@link ToolConfig#load}; programmatic library users may also construct
 * instances directly.
 *
 * @param artifactRepositories Additional remote Maven repositories for JAR resolution.
 * @param cacheDir Cache root for downloaded recipe JARs. Supports {@code ~} and {@code ${ENV_VAR}}
 *     expansion. Recipe artifacts are stored under {@code <cacheDir>/repository}, isolated from the
 *     user's Maven local repository. Project dependencies always resolve from {@code
 *     ~/.m2/repository}. Defaults to {@code ~/.rewriterunner/cache}.
 * @param parse File parsing configuration controlling which extensions and paths are included or
 *     excluded from the LST-building stage.
 * @param subprocessRunTimeout Timeout for build-tool subprocesses in the fallback LST pipeline.
 * @param pluginRunTimeout Timeout for official Gradle/Maven plugin invocations in Stage 0.
 * @param rewriteGradlePluginVersion Version of the official OpenRewrite Gradle plugin used by Stage
 *     0 plugin-first execution.
 * @param rewriteMavenPluginVersion Version of the official OpenRewrite Maven plugin used by Stage 0
 *     plugin-first execution.
 * @param execution Runner-owned executor configuration. Forked LST execution is the default.
 * @param artifactResolverConnectTimeout TCP connection timeout for Maven Resolver downloads.
 * @param artifactResolverRequestTimeout Socket read/request timeout for Maven Resolver downloads.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ToolConfig(
        List<RepositoryConfig> artifactRepositories,
        String cacheDir,
        ParseConfig parse,
        boolean includeMavenCentral,
        int artifactDownloadThreads,
        Duration subprocessRunTimeout,
        Duration pluginRunTimeout,
        String rewriteGradlePluginVersion,
        String rewriteMavenPluginVersion,
        ExecutionConfig execution,
        Duration artifactResolverConnectTimeout,
        Duration artifactResolverRequestTimeout,
        @JsonIgnore RunnerLogger logger) {
    public ToolConfig() {
        this(NoOpRunnerLogger.INSTANCE);
    }

    public ToolConfig(RunnerLogger logger) {
        this(
                List.of(),
                ToolConfigDefaults.CACHE_DIR,
                new ParseConfig(),
                ToolConfigDefaults.INCLUDE_MAVEN_CENTRAL,
                ToolConfigDefaults.ARTIFACT_DOWNLOAD_THREADS,
                ToolConfigDefaults.SUBPROCESS_RUN_TIMEOUT,
                ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                ToolConfigDefaults.REWRITE_GRADLE_PLUGIN_VERSION,
                ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION,
                new ExecutionConfig(),
                ToolConfigDefaults.ARTIFACT_RESOLVER_CONNECT_TIMEOUT,
                ToolConfigDefaults.ARTIFACT_RESOLVER_REQUEST_TIMEOUT,
                logger);
    }

    /**
     * YAML binding entry point. Every key is optional; an absent key takes the same default the
     * Kotlin data class declared. Jackson would otherwise bind absent primitives to {@code false} /
     * {@code 0}.
     */
    @JsonCreator
    static ToolConfig fromYaml(
            @JsonProperty("artifactRepositories")
                    @Nullable List<RepositoryConfig> artifactRepositories,
            @JsonProperty("cacheDir") @Nullable String cacheDir,
            @JsonProperty("parse") @Nullable ParseConfig parse,
            @JsonProperty("includeMavenCentral") @Nullable Boolean includeMavenCentral,
            @JsonProperty("artifactDownloadThreads") @Nullable Integer artifactDownloadThreads,
            @JsonProperty("subprocessRunTimeout") @Nullable Duration subprocessRunTimeout,
            @JsonProperty("pluginRunTimeout") @Nullable Duration pluginRunTimeout,
            @JsonProperty("rewriteGradlePluginVersion") @Nullable String rewriteGradlePluginVersion,
            @JsonProperty("rewriteMavenPluginVersion") @Nullable String rewriteMavenPluginVersion,
            @JsonProperty("execution") @Nullable ExecutionConfig execution,
            @JsonProperty("artifactResolverConnectTimeout")
                    @Nullable Duration artifactResolverConnectTimeout,
            @JsonProperty("artifactResolverRequestTimeout")
                    @Nullable Duration artifactResolverRequestTimeout) {
        return new ToolConfig(
                artifactRepositories != null ? artifactRepositories : List.of(),
                cacheDir != null ? cacheDir : ToolConfigDefaults.CACHE_DIR,
                parse != null ? parse : new ParseConfig(),
                includeMavenCentral != null
                        ? includeMavenCentral
                        : ToolConfigDefaults.INCLUDE_MAVEN_CENTRAL,
                artifactDownloadThreads != null
                        ? artifactDownloadThreads
                        : ToolConfigDefaults.ARTIFACT_DOWNLOAD_THREADS,
                subprocessRunTimeout != null
                        ? subprocessRunTimeout
                        : ToolConfigDefaults.SUBPROCESS_RUN_TIMEOUT,
                pluginRunTimeout != null ? pluginRunTimeout : ToolConfigDefaults.PLUGIN_RUN_TIMEOUT,
                rewriteGradlePluginVersion != null
                        ? rewriteGradlePluginVersion
                        : ToolConfigDefaults.REWRITE_GRADLE_PLUGIN_VERSION,
                rewriteMavenPluginVersion != null
                        ? rewriteMavenPluginVersion
                        : ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION,
                execution != null ? execution : new ExecutionConfig(),
                artifactResolverConnectTimeout != null
                        ? artifactResolverConnectTimeout
                        : ToolConfigDefaults.ARTIFACT_RESOLVER_CONNECT_TIMEOUT,
                artifactResolverRequestTimeout != null
                        ? artifactResolverRequestTimeout
                        : ToolConfigDefaults.ARTIFACT_RESOLVER_REQUEST_TIMEOUT,
                NoOpRunnerLogger.INSTANCE);
    }

    /**
     * Returns {@code cacheDir} with {@code ~} expanded to the user home directory and environment
     * variable placeholders replaced. Recipe JARs are cached under the returned path's {@code
     * repository/} subdirectory.
     */
    public Path resolvedCacheDir() {
        String dir = interpolateEnvVars(cacheDir, logger);
        if (dir.startsWith("~")) {
            return Paths.get(System.getProperty("user.home"), dir.substring(1));
        }
        return Paths.get(dir);
    }

    /** Returns {@code artifactRepositories} with all environment variable placeholders expanded. */
    public List<RepositoryConfig> resolvedArtifactRepositories() {
        List<RepositoryConfig> resolved = new ArrayList<>(artifactRepositories.size());
        for (RepositoryConfig repo : artifactRepositories) {
            resolved.add(
                    new RepositoryConfig(
                            interpolateEnvVars(repo.url(), logger),
                            repo.username() != null
                                    ? interpolateEnvVars(repo.username(), logger)
                                    : null,
                            repo.password() != null
                                    ? interpolateEnvVars(repo.password(), logger)
                                    : null));
        }
        return resolved;
    }

    /**
     * Resolve plain-text masks with the same override shape as path exclusions: explicit
     * CLI/builder values beat YAML, and both empty falls back to the upstream defaults.
     */
    public List<String> resolvedPlainTextMasks() {
        return resolvedPlainTextMasks(List.of());
    }

    public List<String> resolvedPlainTextMasks(List<String> overridePlainTextMasks) {
        if (!overridePlainTextMasks.isEmpty()) {
            return overridePlainTextMasks;
        }
        if (!parse.plainTextMasks().isEmpty()) {
            return parse.plainTextMasks();
        }
        return ToolConfigDefaults.DEFAULT_PLAIN_TEXT_MASKS;
    }

    public ToolConfig withArtifactRepositories(List<RepositoryConfig> artifactRepositories) {
        return new ToolConfig(
                artifactRepositories,
                cacheDir,
                parse,
                includeMavenCentral,
                artifactDownloadThreads,
                subprocessRunTimeout,
                pluginRunTimeout,
                rewriteGradlePluginVersion,
                rewriteMavenPluginVersion,
                execution,
                artifactResolverConnectTimeout,
                artifactResolverRequestTimeout,
                logger);
    }

    public ToolConfig withCacheDir(String cacheDir) {
        return new ToolConfig(
                artifactRepositories,
                cacheDir,
                parse,
                includeMavenCentral,
                artifactDownloadThreads,
                subprocessRunTimeout,
                pluginRunTimeout,
                rewriteGradlePluginVersion,
                rewriteMavenPluginVersion,
                execution,
                artifactResolverConnectTimeout,
                artifactResolverRequestTimeout,
                logger);
    }

    public ToolConfig withParse(ParseConfig parse) {
        return new ToolConfig(
                artifactRepositories,
                cacheDir,
                parse,
                includeMavenCentral,
                artifactDownloadThreads,
                subprocessRunTimeout,
                pluginRunTimeout,
                rewriteGradlePluginVersion,
                rewriteMavenPluginVersion,
                execution,
                artifactResolverConnectTimeout,
                artifactResolverRequestTimeout,
                logger);
    }

    public ToolConfig withIncludeMavenCentral(boolean includeMavenCentral) {
        return new ToolConfig(
                artifactRepositories,
                cacheDir,
                parse,
                includeMavenCentral,
                artifactDownloadThreads,
                subprocessRunTimeout,
                pluginRunTimeout,
                rewriteGradlePluginVersion,
                rewriteMavenPluginVersion,
                execution,
                artifactResolverConnectTimeout,
                artifactResolverRequestTimeout,
                logger);
    }

    public ToolConfig withArtifactDownloadThreads(int artifactDownloadThreads) {
        return new ToolConfig(
                artifactRepositories,
                cacheDir,
                parse,
                includeMavenCentral,
                artifactDownloadThreads,
                subprocessRunTimeout,
                pluginRunTimeout,
                rewriteGradlePluginVersion,
                rewriteMavenPluginVersion,
                execution,
                artifactResolverConnectTimeout,
                artifactResolverRequestTimeout,
                logger);
    }

    public ToolConfig withSubprocessRunTimeout(Duration subprocessRunTimeout) {
        return new ToolConfig(
                artifactRepositories,
                cacheDir,
                parse,
                includeMavenCentral,
                artifactDownloadThreads,
                subprocessRunTimeout,
                pluginRunTimeout,
                rewriteGradlePluginVersion,
                rewriteMavenPluginVersion,
                execution,
                artifactResolverConnectTimeout,
                artifactResolverRequestTimeout,
                logger);
    }

    public ToolConfig withPluginRunTimeout(Duration pluginRunTimeout) {
        return new ToolConfig(
                artifactRepositories,
                cacheDir,
                parse,
                includeMavenCentral,
                artifactDownloadThreads,
                subprocessRunTimeout,
                pluginRunTimeout,
                rewriteGradlePluginVersion,
                rewriteMavenPluginVersion,
                execution,
                artifactResolverConnectTimeout,
                artifactResolverRequestTimeout,
                logger);
    }

    public ToolConfig withRewriteGradlePluginVersion(String rewriteGradlePluginVersion) {
        return new ToolConfig(
                artifactRepositories,
                cacheDir,
                parse,
                includeMavenCentral,
                artifactDownloadThreads,
                subprocessRunTimeout,
                pluginRunTimeout,
                rewriteGradlePluginVersion,
                rewriteMavenPluginVersion,
                execution,
                artifactResolverConnectTimeout,
                artifactResolverRequestTimeout,
                logger);
    }

    public ToolConfig withRewriteMavenPluginVersion(String rewriteMavenPluginVersion) {
        return new ToolConfig(
                artifactRepositories,
                cacheDir,
                parse,
                includeMavenCentral,
                artifactDownloadThreads,
                subprocessRunTimeout,
                pluginRunTimeout,
                rewriteGradlePluginVersion,
                rewriteMavenPluginVersion,
                execution,
                artifactResolverConnectTimeout,
                artifactResolverRequestTimeout,
                logger);
    }

    public ToolConfig withExecution(ExecutionConfig execution) {
        return new ToolConfig(
                artifactRepositories,
                cacheDir,
                parse,
                includeMavenCentral,
                artifactDownloadThreads,
                subprocessRunTimeout,
                pluginRunTimeout,
                rewriteGradlePluginVersion,
                rewriteMavenPluginVersion,
                execution,
                artifactResolverConnectTimeout,
                artifactResolverRequestTimeout,
                logger);
    }

    public ToolConfig withArtifactResolverConnectTimeout(Duration artifactResolverConnectTimeout) {
        return new ToolConfig(
                artifactRepositories,
                cacheDir,
                parse,
                includeMavenCentral,
                artifactDownloadThreads,
                subprocessRunTimeout,
                pluginRunTimeout,
                rewriteGradlePluginVersion,
                rewriteMavenPluginVersion,
                execution,
                artifactResolverConnectTimeout,
                artifactResolverRequestTimeout,
                logger);
    }

    public ToolConfig withArtifactResolverRequestTimeout(Duration artifactResolverRequestTimeout) {
        return new ToolConfig(
                artifactRepositories,
                cacheDir,
                parse,
                includeMavenCentral,
                artifactDownloadThreads,
                subprocessRunTimeout,
                pluginRunTimeout,
                rewriteGradlePluginVersion,
                rewriteMavenPluginVersion,
                execution,
                artifactResolverConnectTimeout,
                artifactResolverRequestTimeout,
                logger);
    }

    public ToolConfig withLogger(RunnerLogger logger) {
        return new ToolConfig(
                artifactRepositories,
                cacheDir,
                parse,
                includeMavenCentral,
                artifactDownloadThreads,
                subprocessRunTimeout,
                pluginRunTimeout,
                rewriteGradlePluginVersion,
                rewriteMavenPluginVersion,
                execution,
                artifactResolverConnectTimeout,
                artifactResolverRequestTimeout,
                logger);
    }

    private static final YAMLMapper YAML =
            YAMLMapper.builder()
                    .addModule(
                            new SimpleModule()
                                    .addDeserializer(
                                            Duration.class, new DurationConfigDeserializer())
                                    .addDeserializer(
                                            ExecutionMode.class,
                                            new ExecutionModeConfigDeserializer()))
                    .build();

    private static final Pattern ENV_VAR_PLACEHOLDER = Pattern.compile("\\$\\{([^}]+)}");

    /**
     * Load a {@link ToolConfig} from {@code configFile} if it exists, or return a default instance.
     *
     * <p>The YAML text is pre-processed to expand {@code ${VAR_NAME}} placeholders before parsing.
     * Unknown YAML keys are silently ignored.
     *
     * @param configFile Path to {@code rewriterunner.yml}. May be {@code null} or point to a
     *     non-existent file; in either case a default {@link ToolConfig} is returned.
     * @param logger Optional logger for warnings during config loading.
     */
    public static ToolConfig load(@Nullable Path configFile, RunnerLogger logger) {
        if (configFile != null && Files.exists(configFile)) {
            String rawText;
            try {
                rawText = new String(Files.readAllBytes(configFile), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw Unchecked.rethrow(e);
            }
            rejectRemovedPluginJvmArgs(rawText);
            String text = interpolateEnvVars(rawText, logger);
            try {
                return YAML.readValue(text, ToolConfig.class).withLogger(logger);
            } catch (Exception e) {
                throw unwrapConfigException(e);
            }
        }
        return new ToolConfig(logger);
    }

    private static void rejectRemovedPluginJvmArgs(String rawText) {
        for (String line : rawText.split("\r\n|\n|\r", -1)) {
            if (line.stripLeading().startsWith("pluginJvmArgs:")) {
                throw new IllegalArgumentException(
                        "pluginJvmArgs was removed; use execution.plugin.jvmArgs instead");
            }
        }
    }

    private static RuntimeException unwrapConfigException(Exception e) {
        Throwable cause = e;
        while (cause != null) {
            if (cause instanceof IllegalArgumentException) {
                return new IllegalArgumentException(cause.getMessage(), cause);
            }
            cause = cause.getCause();
        }
        return Unchecked.rethrow(e);
    }

    private static String interpolateEnvVars(String text, RunnerLogger logger) {
        Matcher match = ENV_VAR_PLACEHOLDER.matcher(text);
        StringBuilder result = new StringBuilder();
        while (match.find()) {
            String varName = match.group(1);
            String value = System.getenv(varName);
            if (value == null) {
                logger.warn(
                        "Environment variable '"
                                + varName
                                + "' is not set; "
                                + "placeholder '"
                                + match.group()
                                + "' left as-is in config");
            }
            match.appendReplacement(
                    result, Matcher.quoteReplacement(value != null ? value : match.group()));
        }
        match.appendTail(result);
        return result.toString();
    }
}
