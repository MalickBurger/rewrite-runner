package io.github.skhokhlov.rewriterunner.plugin;

import static io.github.skhokhlov.rewriterunner.plugin.PluginExclusionEncoding.groovyString;

import io.github.skhokhlov.rewriterunner.LogicalExecutor;
import io.github.skhokhlov.rewriterunner.RunnerLogger;
import io.github.skhokhlov.rewriterunner.Unchecked;
import io.github.skhokhlov.rewriterunner.config.RepositoryConfig;
import io.github.skhokhlov.rewriterunner.lst.utils.ProcessRunner;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Gradle-side {@link PluginBuildStrategy} implementation.
 *
 * <p>Forwards {@code excludePaths} to the upstream {@code rewrite-gradle-plugin} by emitting {@code
 * exclusion("…")} lines inside the generated init script's {@code rewrite { }} block — the plugin
 * does not expose {@code -P}-style overrides for exclusions, so the DSL is the only supported
 * injection point. Each glob is escaped via {@link PluginExclusionEncoding#groovyString} before
 * substitution. Forwards {@code plainTextMasks} in the same block by clearing the plugin defaults
 * first, then emitting {@code plainTextMask("…")} lines so configured masks replace rather than
 * append.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public class GradlePluginStrategy implements PluginBuildStrategy {
    private final RunnerLogger logger;
    private final Duration timeout;
    private final String rewritePluginVersion;
    private final List<String> pluginJvmArgs;
    private final Consumer<PluginProcessAttempt> attemptCollector;

    public GradlePluginStrategy(
            RunnerLogger logger, Duration timeout, String rewritePluginVersion) {
        this(logger, timeout, rewritePluginVersion, List.of(), attempt -> {});
    }

    public GradlePluginStrategy(
            RunnerLogger logger,
            Duration timeout,
            String rewritePluginVersion,
            List<String> pluginJvmArgs) {
        this(logger, timeout, rewritePluginVersion, pluginJvmArgs, attempt -> {});
    }

    public GradlePluginStrategy(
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
        Path initScript =
                generateInitScript(
                        activeRecipe,
                        recipeArtifacts,
                        effectiveRewriteConfig,
                        includeMavenCentral,
                        artifactRepositories,
                        excludePaths,
                        plainTextMasks);
        try {
            return new DirectPluginExecutor(
                            rootDir,
                            dryRun,
                            (path, cmd, output) -> execute(path, cmd, timeout, output),
                            projectDir,
                            LogicalExecutor.GRADLE_PLUGIN,
                            attemptCollector)
                    .run(
                            new DirectPluginInvocation(
                                    buildCommand(projectDir, rootDir, "rewriteDryRun", initScript),
                                    buildCommand(projectDir, rootDir, "rewriteRun", initScript),
                                    () -> findPatchFiles(projectDir),
                                    output ->
                                            EstimatedTimeSavedResolver.resolve(
                                                    List.of(
                                                            () ->
                                                                    DataTableReader
                                                                            .sumEstimatedTimeSaved(
                                                                                    projectDir
                                                                                            .resolve(
                                                                                                    "build/reports/rewrite/datatables")),
                                                            () ->
                                                                    PluginOutputReader
                                                                            .estimatedTimeSaved(
                                                                                    output))),
                                    exitCode ->
                                            PluginTempFiles.pluginFailureMessage(
                                                    "Gradle rewriteDryRun", exitCode),
                                    exitCode ->
                                            PluginTempFiles.pluginFailureMessage(
                                                    "Gradle rewriteRun", exitCode),
                                    output ->
                                            PluginOutputReader.unresolvedRecipeFailure(
                                                    output, "Gradle rewriteDryRun")));
        } finally {
            try {
                Files.deleteIfExists(initScript);
                if (rewriteConfigContent != null && effectiveRewriteConfig != null) {
                    Files.deleteIfExists(effectiveRewriteConfig);
                }
            } catch (IOException e) {
                throw Unchecked.rethrow(e);
            }
        }
    }

    public final Path generateInitScript(
            String activeRecipe,
            List<String> recipeArtifacts,
            @Nullable Path rewriteConfig,
            boolean includeMavenCentral,
            List<RepositoryConfig> repositories) {
        return generateInitScript(
                activeRecipe,
                recipeArtifacts,
                rewriteConfig,
                includeMavenCentral,
                repositories,
                List.of(),
                List.of());
    }

    public final Path generateInitScript(
            String activeRecipe,
            List<String> recipeArtifacts,
            @Nullable Path rewriteConfig,
            boolean includeMavenCentral,
            List<RepositoryConfig> repositories,
            List<String> excludePaths) {
        return generateInitScript(
                activeRecipe,
                recipeArtifacts,
                rewriteConfig,
                includeMavenCentral,
                repositories,
                excludePaths,
                List.of());
    }

    public final Path generateInitScript(
            String activeRecipe,
            List<String> recipeArtifacts,
            @Nullable Path rewriteConfig,
            boolean includeMavenCentral,
            List<RepositoryConfig> repositories,
            List<String> excludePaths,
            List<String> plainTextMasks) {
        Path initScript =
                PluginTempFiles.createPrivateTempFile("rewrite-runner-plugin-", ".gradle");
        StringBuilder text = new StringBuilder();
        appendLine(text, "initscript {");
        appendLine(text, "    repositories {");
        appendRepositoryDeclarations(text, includeMavenCentral, repositories, "        ");
        appendLine(text, "    }");
        appendLine(text, "    dependencies {");
        appendLine(
                text, "        classpath(\"org.openrewrite:plugin:" + rewritePluginVersion + "\")");
        appendLine(text, "    }");
        appendLine(text, "}");
        appendLine(text, "gradle.beforeSettings { settings ->");
        appendLine(text, "    settings.pluginManagement {");
        appendLine(text, "        repositories {");
        appendRepositoryDeclarations(text, includeMavenCentral, repositories, "            ");
        appendLine(text, "        }");
        appendLine(text, "    }");
        appendLine(text, "    try {");
        appendLine(text, "        settings.dependencyResolutionManagement {");
        appendLine(text, "            repositories {");
        appendRepositoryDeclarations(text, includeMavenCentral, repositories, "                ");
        appendLine(text, "            }");
        appendLine(text, "        }");
        appendLine(text, "    } catch (MissingMethodException ignored) {");
        appendLine(
                text,
                "        // Gradle versions before dependencyResolutionManagement still use project"
                        + " repositories.");
        appendLine(text, "    }");
        appendLine(text, "}");
        appendLine(text, "rootProject {");
        appendLine(text, "    apply plugin: org.openrewrite.gradle.RewritePlugin");
        appendLine(text, "    rewrite {");
        appendLine(text, "        exportDatatables = true");
        appendLine(text, "        activeRecipe(\"" + groovyString(activeRecipe) + "\")");
        if (rewriteConfig != null) {
            appendLine(
                    text,
                    "        configFile = file(\""
                            + groovyString(rewriteConfig.toAbsolutePath().toString())
                            + "\")");
        }
        for (String line : PluginExclusionEncoding.gradleDsl(excludePaths)) {
            appendLine(text, "        " + line);
        }
        if (!plainTextMasks.isEmpty()) {
            appendLine(text, "        plainTextMasks.clear()");
            for (String mask : plainTextMasks) {
                appendLine(text, "        plainTextMask(\"" + groovyString(mask) + "\")");
            }
        }
        appendLine(text, "    }");
        if (!recipeArtifacts.isEmpty()) {
            appendLine(text, "    dependencies {");
            for (String artifact : recipeArtifacts) {
                String coordinate = groovyString(gradleRecipeCoordinate(artifact));
                appendLine(text, "        add(\"rewrite\", \"" + coordinate + "\")");
            }
            appendLine(text, "    }");
        }
        appendLine(text, "}");
        appendLine(text, "allprojects {");
        appendLine(text, "    repositories {");
        appendRepositoryDeclarations(text, includeMavenCentral, repositories, "        ");
        appendLine(text, "    }");
        appendLine(text, "}");
        try {
            // NOTE(java-port): File.writeText encodes with replacement like getBytes;
            // Files.writeString
            // would throw on an unpaired surrogate instead.
            Files.write(initScript, text.toString().getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw Unchecked.rethrow(e);
        }
        return initScript;
    }

    private static String gradleRecipeCoordinate(String coordinate) {
        String[] parts = coordinate.split(Pattern.quote(":"), -1);
        if (parts.length == 2) {
            return coordinate + ":latest.release";
        } else if (parts.length == 3 && parts[2].equalsIgnoreCase("LATEST")) {
            return parts[0] + ":" + parts[1] + ":latest.release";
        } else {
            return coordinate;
        }
    }

    private static void appendRepositoryDeclarations(
            StringBuilder text,
            boolean includeMavenCentral,
            List<RepositoryConfig> repositories,
            String indent) {
        if (includeMavenCentral) {
            appendLine(text, indent + "mavenCentral()");
            appendLine(text, indent + "gradlePluginPortal()");
        }
        for (RepositoryConfig repo : repositories) {
            appendLine(text, indent + "maven {");
            appendLine(text, indent + "    url = uri(\"" + groovyString(repo.url()) + "\")");
            if (repo.username() != null || repo.password() != null) {
                appendLine(text, indent + "    credentials {");
                String username = repo.username();
                if (username != null) {
                    appendLine(
                            text, indent + "        username = \"" + groovyString(username) + "\"");
                }
                String password = repo.password();
                if (password != null) {
                    appendLine(
                            text, indent + "        password = \"" + groovyString(password) + "\"");
                }
                appendLine(text, indent + "    }");
            }
            appendLine(text, indent + "}");
        }
    }

    /** Kotlin's {@code StringBuilder.appendLine(value)}: the value followed by {@code '\n'}. */
    private static void appendLine(StringBuilder text, String value) {
        text.append(value).append('\n');
    }

    public @Nullable Integer execute(Path projectDir, List<String> command, Duration timeout) {
        return execute(projectDir, command, timeout, null);
    }

    public @Nullable Integer execute(
            Path projectDir,
            List<String> command,
            Duration timeout,
            @Nullable StringBuilder output) {
        return ProcessRunner.runProcess(
                projectDir, command, null, output, timeout, "pluginTimeout", Map.of(), logger);
    }

    private List<String> buildCommand(Path projectDir, Path rootDir, String task, Path initScript) {
        List<String> command = new ArrayList<>();
        command.add(ProcessRunner.resolveGradleCommand(projectDir, rootDir));
        command.add(task);
        command.add("--init-script");
        command.add(initScript.toAbsolutePath().toString());
        command.add("--no-daemon");
        command.add("--no-configuration-cache");
        command.add("--no-parallel");
        command.add("-S");
        command.add("-i");
        // With --no-daemon the build runs in a forked build JVM whose heap is governed by
        // org.gradle.jvmargs (GRADLE_OPTS only reaches the throwaway client VM). A command-line
        // -D is the highest-precedence source, so this beats the project's gradle.properties —
        // but it replaces, not merges, any org.gradle.jvmargs the project declared.
        if (!pluginJvmArgs.isEmpty()) {
            command.add("-Dorg.gradle.jvmargs=" + String.join(" ", pluginJvmArgs));
        }
        return command;
    }

    private static List<DirectPluginPatchFile> findPatchFiles(Path projectDir) {
        try (Stream<Path> paths =
                Files.find(
                        projectDir,
                        Integer.MAX_VALUE,
                        (path, attributes) ->
                                attributes.isRegularFile()
                                        && path.getFileName().toString().equals("rewrite.patch")
                                        && path.endsWith("build/reports/rewrite/rewrite.patch"))) {
            List<Path> sorted = new ArrayList<>(paths.toList());
            sorted.sort(Comparator.naturalOrder());
            List<DirectPluginPatchFile> patchFiles = new ArrayList<>(sorted.size());
            for (Path path : sorted) {
                patchFiles.add(
                        new DirectPluginPatchFile(
                                path, path.getParent().getParent().getParent().getParent()));
            }
            return patchFiles;
        } catch (IOException e) {
            throw Unchecked.rethrow(e);
        }
    }
}
