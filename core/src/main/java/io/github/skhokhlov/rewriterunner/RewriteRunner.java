package io.github.skhokhlov.rewriterunner;

import io.github.skhokhlov.rewriterunner.apply.ChangeWriter;
import io.github.skhokhlov.rewriterunner.config.RepositoryConfig;
import io.github.skhokhlov.rewriterunner.lst.BuiltinParserProviders;
import io.github.skhokhlov.rewriterunner.lst.ParserRegistration;
import io.github.skhokhlov.rewriterunner.lst.ParserRegistry;
import io.github.skhokhlov.rewriterunner.lst.RunnerConfiguration;

import org.jspecify.annotations.Nullable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Programmatic entry point for running OpenRewrite recipes against a project directory.
 *
 * <p>By default this class is a coordinator: it attempts the official Gradle/Maven plugin and runs
 * any required LST work in a short-lived worker JVM. Select {@link ExecutionMode#IN_PROCESS} only
 * when a caller needs rich OpenRewrite Results or an in-memory/custom {@link ChangeWriter}.
 */
public final class RewriteRunner {
    private final Builder config;
    private final List<ParserRegistration> parsers;

    private RewriteRunner(Builder config) {
        this.config = config;
        this.parsers =
                config.parserRegistrations.stream().map(ParserRegistration::snapshot).toList();
    }

    /** Execute the configured recipe and return diffs, write outcomes, and executor diagnostics. */
    public RunResult run() {
        return new RunCoordinator(config, parsers).run();
    }

    /** Create a new builder. */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Locate rewriterunner.yml/.yaml case-insensitively in a configuration directory.
     *
     * <p>Internal API: not part of the supported library surface.
     */
    public static @Nullable Path findConfigCaseInsensitive(Path dir) {
        try (Stream<Path> stream = Files.list(dir)) {
            return stream.filter(
                            it -> {
                                String name = it.getFileName().toString().toLowerCase(Locale.ROOT);
                                return name.equals("rewriterunner.yml")
                                        || name.equals("rewriterunner.yaml");
                            })
                    .findFirst()
                    .orElse(null);
        } catch (Exception e) {
            return null;
        }
    }

    /** Builder for {@link RewriteRunner}. */
    public static final class Builder {
        // NOTE(java-port): the Kotlin `internal var ... private set` properties are package-private
        // fields (read by RunCoordinator and the same-package tests); only this class assigns them.
        Path projectDir = Paths.get(".");
        String activeRecipe = "";
        List<String> recipeArtifacts = List.of();
        @Nullable Path rewriteConfig = null;
        @Nullable String rewriteConfigContent = null;
        @Nullable Path cacheDir = null;
        @Nullable Path configFile = null;
        boolean dryRun = false;
        boolean skipPluginRun = false;
        @Nullable Boolean includeMavenCentral = null;
        @Nullable Integer artifactDownloadThreads = null;
        @Nullable Duration subprocessRunTimeout = null;
        @Nullable Duration pluginRunTimeout = null;
        @Nullable Duration artifactResolverConnectTimeout = null;
        @Nullable Duration artifactResolverRequestTimeout = null;
        List<RepositoryConfig> artifactRepositories = List.of();
        List<String> excludePaths = List.of();
        List<String> plainTextMasks = List.of();
        @Nullable ExecutionMode executionMode = null;
        @Nullable List<String> executorJvmArgs = null;
        @Nullable List<String> pluginExecutorJvmArgs = null;
        @Nullable List<String> lstWorkerJvmArgs = null;
        @Nullable Duration lstWorkerTimeout = null;
        @Nullable WorkerCommandFactory workerCommandFactory = null;
        RunnerLogger logger = NoOpRunnerLogger.INSTANCE;
        @Nullable ChangeWriter changeWriter = null;

        List<ParserRegistration> parserRegistrations = BuiltinParserProviders.registrations();

        public Builder() {}

        /** Inspect and edit parser registrations. Repeated calls see previous changes. */
        public Builder configure(Consumer<RunnerConfiguration> configurator) {
            RunnerConfiguration configuration =
                    new RunnerConfiguration(
                            parserRegistrations.stream()
                                    .map(ParserRegistration::snapshot)
                                    .toList());
            configurator.accept(configuration);
            parserRegistrations = new ParserRegistry(configuration.getParsers()).getRegistrations();
            return this;
        }

        /** Root directory of the project to analyse. Defaults to the current directory. */
        public Builder projectDir(Path path) {
            projectDir = path;
            return this;
        }

        /** Fully qualified OpenRewrite recipe name. Required before {@link #build}. */
        public Builder activeRecipe(String name) {
            activeRecipe = name;
            return this;
        }

        /** Add one Maven recipe artifact coordinate. */
        public Builder recipeArtifact(String coordinate) {
            List<String> updated = new ArrayList<>(recipeArtifacts);
            updated.add(coordinate);
            recipeArtifacts = updated;
            return this;
        }

        /** Replace all recipe artifact coordinates. */
        public Builder recipeArtifacts(List<String> coordinates) {
            recipeArtifacts = coordinates;
            return this;
        }

        /** Explicit rewrite.yaml path. */
        public Builder rewriteConfig(Path path) {
            rewriteConfig = path;
            return this;
        }

        /** Inline rewrite.yaml content, which takes precedence over {@link #rewriteConfig}. */
        public Builder rewriteConfigContent(String content) {
            rewriteConfigContent = content;
            return this;
        }

        /** Cache root for recipe artifacts. */
        public Builder cacheDir(Path path) {
            cacheDir = path;
            return this;
        }

        /** Explicit rewriterunner.yml path. */
        public Builder configFile(Path path) {
            configFile = path;
            return this;
        }

        /** Run recipes without writing project files. */
        public Builder dryRun(boolean value) {
            dryRun = value;
            return this;
        }

        /** Bypass the official plugin attempt and use the selected LST execution mode directly. */
        public Builder skipPluginRun(boolean value) {
            skipPluginRun = value;
            return this;
        }

        /** Number of parallel artifact download threads. */
        public Builder artifactDownloadThreads(int n) {
            artifactDownloadThreads = n;
            return this;
        }

        /** Timeout for build-tool subprocesses used while resolving an LST classpath. */
        public Builder subprocessRunTimeout(Duration timeout) {
            subprocessRunTimeout = timeout;
            return this;
        }

        /** Timeout for the official Gradle/Maven plugin invocation. */
        public Builder pluginRunTimeout(Duration timeout) {
            pluginRunTimeout = timeout;
            return this;
        }

        /** JVM arguments shared by runner-owned plugin and worker executors. */
        public Builder executorJvmArgs(List<String> args) {
            executorJvmArgs = args;
            return this;
        }

        /** JVM arguments appended for the official Gradle/Maven plugin executor. */
        public Builder pluginExecutorJvmArgs(List<String> args) {
            pluginExecutorJvmArgs = args;
            return this;
        }

        /** JVM arguments appended for the LST worker executor. */
        public Builder lstWorkerJvmArgs(List<String> args) {
            lstWorkerJvmArgs = args;
            return this;
        }

        /** Optional timeout for the complete LST worker process. {@code null} is unlimited. */
        public Builder lstWorkerTimeout(@Nullable Duration timeout) {
            lstWorkerTimeout = timeout;
            return this;
        }

        /**
         * Select {@link ExecutionMode#FORKED} (default) or explicit {@link
         * ExecutionMode#IN_PROCESS}.
         */
        public Builder executionMode(ExecutionMode mode) {
            executionMode = mode;
            return this;
        }

        /** Advanced structured override for the LST worker launcher. */
        public Builder workerCommandFactory(WorkerCommandFactory factory) {
            workerCommandFactory = factory;
            return this;
        }

        /** TCP connection timeout for Maven Resolver artifact downloads. */
        public Builder artifactResolverConnectTimeout(Duration timeout) {
            artifactResolverConnectTimeout = timeout;
            return this;
        }

        /** Socket read/request timeout for Maven Resolver artifact downloads. */
        public Builder artifactResolverRequestTimeout(Duration timeout) {
            artifactResolverRequestTimeout = timeout;
            return this;
        }

        /**
         * Override whether the runner adds Maven Central for artifact resolution. Maven Stage 0
         * retains repositories declared by project POMs and Maven settings.
         */
        public Builder includeMavenCentral(boolean value) {
            includeMavenCentral = value;
            return this;
        }

        /** Add an extra Maven repository. Repeated calls accumulate. */
        public Builder artifactRepository(RepositoryConfig repo) {
            List<RepositoryConfig> updated = new ArrayList<>(artifactRepositories);
            updated.add(repo);
            artifactRepositories = updated;
            return this;
        }

        /** Replace the list of extra Maven repositories. */
        public Builder artifactRepositories(List<RepositoryConfig> repos) {
            artifactRepositories = repos;
            return this;
        }

        /** Project-relative glob patterns to exclude from plugin and LST parsing. */
        public Builder excludePaths(List<String> paths) {
            excludePaths = paths;
            return this;
        }

        /** Glob patterns for otherwise-unhandled files to parse as plain text. */
        public Builder plainTextMasks(List<String> masks) {
            plainTextMasks = masks;
            return this;
        }

        /** Logger for lifecycle and diagnostic events. */
        public Builder logger(RunnerLogger logger) {
            this.logger = logger;
            return this;
        }

        /**
         * Internal test/application seam; forked execution deliberately rejects this writer.
         *
         * <p>Internal API: not part of the supported library surface.
         */
        public Builder changeWriter(ChangeWriter changeWriter) {
            this.changeWriter = changeWriter;
            return this;
        }

        /** Construct a runner after validating the required recipe name. */
        public RewriteRunner build() {
            if (activeRecipe.isBlank()) {
                throw new IllegalStateException("activeRecipe must be set before calling build()");
            }
            return new RewriteRunner(this);
        }
    }
}
