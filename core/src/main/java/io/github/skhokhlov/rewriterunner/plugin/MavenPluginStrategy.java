package io.github.skhokhlov.rewriterunner.plugin;

import io.github.skhokhlov.rewriterunner.LogicalExecutor;
import io.github.skhokhlov.rewriterunner.RunnerLogger;
import io.github.skhokhlov.rewriterunner.Unchecked;
import io.github.skhokhlov.rewriterunner.config.RepositoryConfig;
import io.github.skhokhlov.rewriterunner.lst.utils.ProcessRunner;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Maven-side {@link PluginBuildStrategy} implementation.
 *
 * <p>Pins the plugin's patch output to a private temp directory via {@code
 * -DreportOutputDirectory=<dir>} (note: the rewrite-maven-plugin's documented user property is
 * unprefixed — {@code -Drewrite.reportOutputDirectory=} is silently ignored). This sidesteps
 * per-version default-path drift (older docs say {@code target/site/rewrite/}, current plugin
 * defaults to {@code target/rewrite/}). Also pins {@code -Drewrite.runPerSubmodule=false} so user
 * pom configuration cannot redirect the plugin into per-submodule mode that would race/overwrite
 * the shared output file.
 *
 * <p>Forwards {@code excludePaths} to the upstream {@code rewrite-maven-plugin} via the {@code
 * -Drewrite.exclusions=<csv>} system property, joined into a comma-separated list of globs.
 * Forwards {@code plainTextMasks} the same way via {@code -Drewrite.plainTextMasks=<csv>}.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public class MavenPluginStrategy implements PluginBuildStrategy {
    private final RunnerLogger logger;
    private final Duration timeout;
    private final String rewritePluginVersion;
    private final List<String> pluginJvmArgs;
    private final Consumer<PluginProcessAttempt> attemptCollector;
    private final ThreadLocal<List<String>> repositorySecrets = new ThreadLocal<>();

    public MavenPluginStrategy(RunnerLogger logger, Duration timeout, String rewritePluginVersion) {
        this(logger, timeout, rewritePluginVersion, List.of(), attempt -> {});
    }

    public MavenPluginStrategy(
            RunnerLogger logger,
            Duration timeout,
            String rewritePluginVersion,
            List<String> pluginJvmArgs) {
        this(logger, timeout, rewritePluginVersion, pluginJvmArgs, attempt -> {});
    }

    public MavenPluginStrategy(
            RunnerLogger logger,
            Duration timeout,
            String rewritePluginVersion,
            List<String> pluginJvmArgs,
            Consumer<PluginProcessAttempt> attemptCollector) {
        this.logger = logger;
        this.timeout = timeout;
        this.rewritePluginVersion = rewritePluginVersion;
        this.pluginJvmArgs = pluginJvmArgs;
        this.attemptCollector = attemptCollector;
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
        Path createdRewriteConfig = PluginTempFiles.createRewriteConfigFile(rewriteConfigContent);
        Path effectiveRewriteConfig =
                createdRewriteConfig != null ? createdRewriteConfig : rewriteConfig;
        Path reportDir = PluginTempFiles.createPrivateTempDirectory("rewrite-runner-report-");
        List<String> secrets = new ArrayList<>();
        for (RepositoryConfig repo : artifactRepositories) {
            String username = repo.username();
            if (username != null) {
                secrets.add(username);
            }
            String password = repo.password();
            if (password != null) {
                secrets.add(password);
            }
        }
        secrets.removeIf(String::isEmpty);
        secrets.sort(Comparator.comparingInt(String::length).reversed());
        try {
            MavenRepositoryIntegration repositories;
            try {
                if (artifactRepositories.isEmpty()) {
                    repositories = null;
                } else {
                    requireNoExtensionOverride(projectDir);
                    repositories =
                            new MavenRepositoryIntegration(
                                    reportDir, includeMavenCentral, artifactRepositories);
                }
            } catch (Exception e) {
                return repositoryIntegrationFailure(e);
            }
            List<String> repositoryArguments =
                    repositories != null ? repositories.getArguments() : List.of();
            return new DirectPluginExecutor(
                            rootDir,
                            dryRun,
                            (dir, command, output) -> {
                                repositorySecrets.set(secrets);
                                try {
                                    if (repositories != null) {
                                        try {
                                            Files.deleteIfExists(
                                                    reportDir.resolve("repositories-ready"));
                                        } catch (IOException e) {
                                            throw Unchecked.rethrow(e);
                                        }
                                    }
                                    // Keep internal output intact: verification uses exact upstream
                                    // markers.
                                    return execute(dir, command, output);
                                } finally {
                                    repositorySecrets.remove();
                                }
                            },
                            projectDir,
                            LogicalExecutor.MAVEN_PLUGIN,
                            attemptCollector)
                    .run(
                            new DirectPluginInvocation(
                                    buildCommand(
                                            projectDir,
                                            rootDir,
                                            "dryRun",
                                            activeRecipe,
                                            recipeArtifacts,
                                            effectiveRewriteConfig,
                                            reportDir,
                                            excludePaths,
                                            plainTextMasks,
                                            repositoryArguments),
                                    buildCommand(
                                            projectDir,
                                            rootDir,
                                            "run",
                                            activeRecipe,
                                            recipeArtifacts,
                                            effectiveRewriteConfig,
                                            reportDir,
                                            excludePaths,
                                            plainTextMasks,
                                            repositoryArguments),
                                    () -> findPatchFiles(projectDir, reportDir),
                                    output ->
                                            EstimatedTimeSavedResolver.resolve(
                                                    List.of(
                                                            () ->
                                                                    DataTableReader
                                                                            .sumEstimatedTimeSaved(
                                                                                    reportDir
                                                                                            .resolve(
                                                                                                    "datatables")),
                                                            () ->
                                                                    DataTableReader
                                                                            .sumEstimatedTimeSaved(
                                                                                    projectDir
                                                                                            .resolve(
                                                                                                    "target/rewrite/datatables")),
                                                            () ->
                                                                    PluginOutputReader
                                                                            .estimatedTimeSaved(
                                                                                    output))),
                                    exitCode -> {
                                        if (repositories != null && !repositories.getReady()) {
                                            return "Maven repository integration did not"
                                                    + " initialize; "
                                                    + PluginTempFiles.pluginFailureMessage(
                                                            "Maven rewrite:dryRun", exitCode);
                                        } else {
                                            return PluginTempFiles.pluginFailureMessage(
                                                    "Maven rewrite:dryRun", exitCode);
                                        }
                                    },
                                    exitCode ->
                                            PluginTempFiles.pluginFailureMessage(
                                                    "Maven rewrite:run", exitCode),
                                    output -> {
                                        if (repositories != null && !repositories.getReady()) {
                                            return "Maven repository integration did not"
                                                    + " initialize; falling back to LST";
                                        } else {
                                            String failure =
                                                    PluginOutputReader.unresolvedRecipeFailure(
                                                            output, "Maven rewrite:dryRun");
                                            return failure != null
                                                    ? redact(failure, secrets)
                                                    : null;
                                        }
                                    }));
        } finally {
            try {
                PluginTempFiles.deleteRecursively(reportDir);
            } catch (Exception e) {
                logger.warn(
                        "Maven plugin: failed to clean up report dir "
                                + reportDir
                                + ": "
                                + e.getMessage());
            }
            if (rewriteConfigContent != null && effectiveRewriteConfig != null) {
                try {
                    Files.deleteIfExists(effectiveRewriteConfig);
                } catch (IOException e) {
                    throw Unchecked.rethrow(e);
                }
            }
        }
    }

    public final List<String> buildCommand(
            Path projectDir,
            String goal,
            String activeRecipe,
            List<String> recipeArtifacts,
            @Nullable Path rewriteConfig,
            Path reportOutputDirectory) {
        return buildCommand(
                projectDir,
                projectDir,
                goal,
                activeRecipe,
                recipeArtifacts,
                rewriteConfig,
                reportOutputDirectory,
                List.of(),
                List.of(),
                List.of());
    }

    public final List<String> buildCommand(
            Path projectDir,
            String goal,
            String activeRecipe,
            List<String> recipeArtifacts,
            @Nullable Path rewriteConfig,
            Path reportOutputDirectory,
            List<String> excludePaths) {
        return buildCommand(
                projectDir,
                projectDir,
                goal,
                activeRecipe,
                recipeArtifacts,
                rewriteConfig,
                reportOutputDirectory,
                excludePaths,
                List.of(),
                List.of());
    }

    public final List<String> buildCommand(
            Path projectDir,
            String goal,
            String activeRecipe,
            List<String> recipeArtifacts,
            @Nullable Path rewriteConfig,
            Path reportOutputDirectory,
            List<String> excludePaths,
            List<String> plainTextMasks) {
        return buildCommand(
                projectDir,
                projectDir,
                goal,
                activeRecipe,
                recipeArtifacts,
                rewriteConfig,
                reportOutputDirectory,
                excludePaths,
                plainTextMasks,
                List.of());
    }

    public final List<String> buildCommand(
            Path projectDir,
            Path rootDir,
            String goal,
            String activeRecipe,
            List<String> recipeArtifacts,
            @Nullable Path rewriteConfig,
            Path reportOutputDirectory,
            List<String> excludePaths,
            List<String> plainTextMasks,
            List<String> repositoryArguments) {
        List<String> command = new ArrayList<>();
        command.add(ProcessRunner.resolveMavenCommand(projectDir, rootDir));
        command.addAll(repositoryArguments);
        command.add("-U");
        command.add("--no-transfer-progress");
        command.add("--batch-mode");
        command.add(
                "org.openrewrite.maven:rewrite-maven-plugin:" + rewritePluginVersion + ":" + goal);
        command.add("-Drewrite.activeRecipes=" + activeRecipe);
        // The rewrite-maven-plugin's documented user property for reportOutputDirectory is
        // unprefixed (see https://openrewrite.github.io/rewrite-maven-plugin/dryRun-mojo.html);
        // -Drewrite.reportOutputDirectory is silently ignored. runPerSubmodule, by contrast, is
        // exposed as `rewrite.runPerSubmodule`.
        command.add("-DreportOutputDirectory=" + reportOutputDirectory.toAbsolutePath());
        command.add("-Drewrite.exportDatatables=true");
        command.add("-Drewrite.runPerSubmodule=false");
        if (!recipeArtifacts.isEmpty()) {
            command.add("-Drewrite.recipeArtifactCoordinates=" + String.join(",", recipeArtifacts));
        }
        String exclusions = PluginExclusionEncoding.mavenCsv(excludePaths);
        if (exclusions != null) {
            command.add("-Drewrite.exclusions=" + exclusions);
        }
        if (!plainTextMasks.isEmpty()) {
            command.add("-Drewrite.plainTextMasks=" + String.join(",", plainTextMasks));
        }
        if (rewriteConfig != null) {
            command.add("-Drewrite.configLocation=" + rewriteConfig.toAbsolutePath());
        }
        return command;
    }

    public @Nullable Integer execute(
            Path projectDir, List<String> command, @Nullable StringBuilder output) {
        return ProcessRunner.runProcess(
                projectDir,
                command,
                null,
                output,
                timeout,
                "pluginTimeout",
                buildEnv(),
                redactingLogger());
    }

    /** {@link #buildEnv(String)} with the inherited {@code MAVEN_OPTS} environment variable. */
    public final Map<String, String> buildEnv() {
        return buildEnv(System.getenv("MAVEN_OPTS"));
    }

    /**
     * Build the subprocess environment overrides for the Maven plugin invocation.
     *
     * <p>When {@code pluginJvmArgs} is non-empty, our args are appended <b>after</b> any inherited
     * {@code existingMavenOpts} so that on a conflicting flag (e.g. {@code -Xmx}) ours wins (last
     * value wins) while the user's other options are preserved. The standard Maven 3.x launcher
     * ({@code bin/mvn} and {@code bin/mvn.cmd}) places a project {@code .mvn/jvm.config}
     * <b>before</b> {@code MAVEN_OPTS} on the {@code java} command line, so our {@code MAVEN_OPTS}
     * also wins over {@code .mvn/jvm.config} for conflicting flags; the project's non-conflicting
     * {@code jvm.config} entries still apply (they remain on the command line). Returns an empty
     * map (no override) when no args are configured, leaving the inherited environment untouched.
     *
     * <p>Internal API: not part of the supported library surface.
     */
    public final Map<String, String> buildEnv(@Nullable String existingMavenOpts) {
        if (pluginJvmArgs.isEmpty()) {
            return Map.of();
        }
        String ours = String.join(" ", pluginJvmArgs);
        List<String> parts = new ArrayList<>();
        if (existingMavenOpts != null && !existingMavenOpts.isBlank()) {
            parts.add(existingMavenOpts);
        }
        parts.add(ours);
        String merged = String.join(" ", parts);
        return Collections.singletonMap("MAVEN_OPTS", merged);
    }

    private PluginRunResult.Failed repositoryIntegrationFailure(Exception failure) {
        // Malformed URLs and transport errors can contain secrets; use known-safe diagnostics.
        String detail;
        if (failure instanceof MavenRepositoryIntegrationException) {
            detail = failure.getMessage();
        } else {
            detail = failure.getClass().getSimpleName();
        }
        return new PluginRunResult.Failed(
                "Maven repository integration failed: " + detail + "; falling back to LST");
    }

    private static String redact(String message, List<String> secrets) {
        String text = message;
        for (String secret : secrets) {
            text = text.replace(secret, "<redacted>");
        }
        return text;
    }

    private RunnerLogger redactingLogger() {
        List<String> current = repositorySecrets.get();
        List<String> secrets = current != null ? current : List.of();
        if (secrets.isEmpty()) {
            return logger;
        }
        return new RunnerLogger() {
            @Override
            public void lifecycle(String message) {
                logger.lifecycle(redact(message, secrets));
            }

            @Override
            public void info(String message) {
                logger.info(redact(message, secrets));
            }

            @Override
            public void debug(String message) {
                logger.debug(redact(message, secrets));
            }

            @Override
            public void warn(String message) {
                logger.warn(redact(message, secrets));
            }

            @Override
            public void error(String message, @Nullable Throwable cause) {
                logger.error(redact(message, secrets));
            }
        };
    }

    private void requireNoExtensionOverride(Path projectDir) throws IOException {
        List<String> inherited = new ArrayList<>();
        for (String name :
                List.of(
                        "MAVEN_OPTS",
                        "MAVEN_ARGS",
                        "JAVA_TOOL_OPTIONS",
                        "JDK_JAVA_OPTIONS",
                        "_JAVA_OPTIONS")) {
            String value = System.getenv(name);
            if (value != null) {
                inherited.add(value);
            }
        }
        inherited.addAll(pluginJvmArgs);
        List<String> config = new ArrayList<>();
        for (Path dir = projectDir.toAbsolutePath(); dir != null; dir = dir.getParent()) {
            for (Path candidate :
                    List.of(dir.resolve(".mvn/jvm.config"), dir.resolve(".mvn/maven.config"))) {
                if (Files.exists(candidate)) {
                    config.add(Files.readString(candidate));
                }
            }
        }
        List<String> all = new ArrayList<>(inherited);
        all.addAll(config);
        for (String value : all) {
            if (value.contains("maven.ext.class.path")) {
                throw new MavenRepositoryIntegrationException(
                        "Existing Maven extension classpath cannot be safely augmented");
            }
        }
    }

    private static List<DirectPluginPatchFile> findPatchFiles(Path projectDir, Path reportDir) {
        Path patch = reportDir.resolve("rewrite.patch");
        if (!Files.exists(patch)) {
            return List.of();
        }
        return List.of(new DirectPluginPatchFile(patch, projectDir));
    }
}
