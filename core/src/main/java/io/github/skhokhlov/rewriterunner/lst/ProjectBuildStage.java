package io.github.skhokhlov.rewriterunner.lst;

import io.github.skhokhlov.rewriterunner.ParseFailure;
import io.github.skhokhlov.rewriterunner.RunnerLogger;
import io.github.skhokhlov.rewriterunner.Unchecked;
import io.github.skhokhlov.rewriterunner.UsedExecutionStage;
import io.github.skhokhlov.rewriterunner.config.ToolConfigDefaults;
import io.github.skhokhlov.rewriterunner.lst.utils.BuildToolKind;
import io.github.skhokhlov.rewriterunner.lst.utils.BuildUnit;
import io.github.skhokhlov.rewriterunner.lst.utils.BuildUnitDiscoveryResult;
import io.github.skhokhlov.rewriterunner.lst.utils.ClasspathResolutionResult;
import io.github.skhokhlov.rewriterunner.lst.utils.GradleProjectData;
import io.github.skhokhlov.rewriterunner.lst.utils.ProcessRunner;
import io.github.skhokhlov.rewriterunner.lst.utils.ProjectClassDirs;

import org.jspecify.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Stage 1 of the LST classpath-resolution pipeline: extract the project's compile classpath by
 * invoking its own build tool (Maven or Gradle).
 *
 * <p><b>Why Stage 1?</b> The most accurate way to obtain the exact JAR set the project actually
 * compiles against is to ask the build tool itself. This accounts for BOM imports, version
 * catalogs, dependency management, and plugin-contributed dependencies that are difficult to
 * reproduce by static parsing alone.
 *
 * <p><b>Build unit discovery:</b> Root descriptors keep the historical single-root invocation for
 * that tool. If a tool has no root descriptor, top-most subdirectory descriptors become build
 * units, so root-less monorepos can still use build-tool classpaths. Maven and Gradle units are
 * non-exclusive and their results are merged. Root-level wrappers are reused when subdirectory
 * units do not have their own wrappers.
 *
 * <p><b>Maven:</b> Runs {@code mvnw dependency:build-classpath} (using the Maven wrapper if
 * present, otherwise {@code mvn}). The classpath is written to a temp file via {@code
 * -Dmdep.outputFile} and then parsed. The {@code test} scope is included ({@code
 * -DincludeScope=test}) so test-only dependencies are available when recipes analyse test sources.
 *
 * <p><b>Gradle:</b> Injects a temporary Gradle init script that registers a {@code
 * printClasspathForOpenRewrite} task. The task resolves the project's {@code testRuntimeClasspath}
 * (falling back through {@code runtimeClasspath}, {@code testCompileClasspath}, {@code
 * compileClasspath}, and {@code default} in that order) and prints each JAR path to stdout. The
 * Gradle wrapper ({@code gradlew}) is used when present; otherwise the system {@code gradle}
 * command is used.
 *
 * <p><b>Failure behaviour:</b> Per-unit failures — non-zero exit code, process timeout, missing
 * build tool, unexpected exception, or capped discovery — are logged as warnings. {@link
 * #extractClasspath} returns the merged classpath only when every discovered unit completes.
 * Partial coverage returns {@code null} so the pipeline falls through to {@link
 * DependencyResolutionStage} (Stage 2).
 *
 * <p><b>Compilation:</b> After a successful Stage 1, {@link #tryCompile} is called if the project
 * has no pre-compiled class directories. {@link LstBuilder} appends compiled {@code .class}
 * directories once after the winning stage is selected so that intra-project type references
 * resolve correctly.
 *
 * <p><b>Extensibility:</b> The class is {@code open} with {@code open} methods so tests can
 * subclass it to inject a fake classpath without spawning real processes.
 */
public class ProjectBuildStage implements ClasspathStage {
    protected final RunnerLogger logger;
    private final Duration processTimeout;
    private Function<Path, @Nullable Map<String, GradleProjectData>> gradleProjectDataCollector;

    public ProjectBuildStage(RunnerLogger logger) {
        this(logger, ToolConfigDefaults.SUBPROCESS_RUN_TIMEOUT);
    }

    public ProjectBuildStage(RunnerLogger logger, Duration processTimeout) {
        this(logger, processTimeout, path -> null);
    }

    public ProjectBuildStage(
            RunnerLogger logger,
            Duration processTimeout,
            Function<Path, @Nullable Map<String, GradleProjectData>> gradleProjectDataCollector) {
        this.logger = logger;
        this.processTimeout = processTimeout;
        this.gradleProjectDataCollector = gradleProjectDataCollector;
    }

    /** Internal API: not part of the supported library surface. */
    public final void useGradleProjectDataCollector(
            Function<Path, @Nullable Map<String, GradleProjectData>> collector) {
        gradleProjectDataCollector = collector;
    }

    @Override
    public @Nullable ClasspathResolutionResult resolve(
            Path projectDir, List<ParseFailure> parseFailures) {
        logger.info("Stage 1: attempting build-tool classpath extraction");
        List<Path> extracted = extractClasspath(projectDir);
        if (extracted == null) {
            logger.warn(
                    "Stage 1 (build tool) failed: no classpath extracted, falling through to Stage"
                            + " 2");
            return null;
        }

        if (ProjectClassDirs.projectClassDirs(projectDir).isEmpty()) {
            logger.info("No compiled class directories found — attempting compilation");
            tryCompile(projectDir);
        }

        logger.info("Stage 1 succeeded: " + extracted.size() + " JAR(s)");
        Map<String, GradleProjectData> gradleData = gradleProjectDataCollector.apply(projectDir);
        if (gradleData == null
                && ProcessRunner.discoverBuildUnits(projectDir, logger).stream()
                        .anyMatch(it -> it.tool() == BuildToolKind.GRADLE)) {
            logger.warn(
                    "GradleProject markers could not be built — "
                            + "rewrite-gradle recipes may not apply. Run with --info for details.");
        }
        return new ClasspathResolutionResult(extracted, gradleData, UsedExecutionStage.BUILD_TOOL);
    }

    /**
     * Attempts to extract the project's compile classpath by invoking the build tool.
     *
     * <p>Discovers Maven and Gradle build units under {@code projectDir}, invokes each unit's build
     * tool, and returns the distinct union of successful JAR paths.
     *
     * <p>Internal API: not part of the supported library surface.
     *
     * @return The list of JAR paths that make up the project's compile/test classpath, or {@code
     *     null} if no unit could be invoked successfully or every successful unit produced an empty
     *     result. A {@code null} return signals {@link LstBuilder} to fall through to {@link
     *     DependencyResolutionStage}.
     */
    public @Nullable List<Path> extractClasspath(Path projectDir) {
        Set<Path> classpath = new LinkedHashSet<>();
        BuildUnitDiscoveryResult discovery =
                ProcessRunner.discoverBuildUnitResult(projectDir, logger);
        List<BuildUnit> units = discovery.units();
        if (units.isEmpty()) {
            return null;
        }

        int completedUnits = 0;
        for (BuildUnit unit : units) {
            List<Path> unitClasspath =
                    switch (unit.tool()) {
                        case MAVEN -> extractMavenClasspath(unit.dir(), projectDir);
                        case GRADLE -> extractGradleClasspath(unit.dir(), projectDir);
                        case NONE -> null;
                    };
            if (unitClasspath != null) {
                completedUnits++;
                classpath.addAll(unitClasspath);
            }
        }

        if (discovery.truncated() || completedUnits != units.size()) {
            String reason;
            if (discovery.truncated()) {
                reason = "discovery was capped at " + units.size() + " build unit(s)";
            } else {
                reason = "only " + completedUnits + "/" + units.size() + " build unit(s) completed";
            }
            logger.warn(
                    "Stage 1 did not cover the full project: "
                            + reason
                            + "; "
                            + "falling through to Stage 2");
            return null;
        }

        return classpath.isEmpty() ? null : new ArrayList<>(classpath);
    }

    // ─── Maven ───────────────────────────────────────────────────────────────

    private @Nullable List<Path> extractMavenClasspath(Path projectDir, Path rootDir) {
        Path outputFile;
        try {
            outputFile = Files.createTempFile("openrewrite-cp-", ".txt");
        } catch (IOException e) {
            throw Unchecked.rethrow(e);
        }
        try {
            String mvnCmd = ProcessRunner.resolveMavenCommand(projectDir, rootDir);
            List<String> mvnCommand =
                    List.of(
                            mvnCmd,
                            "dependency:build-classpath",
                            "-DincludeScope=test",
                            "-Dmdep.outputFile=" + outputFile.toAbsolutePath());
            logger.debug("Stage 1: running " + String.join(" ", mvnCommand));
            Integer result =
                    ProcessRunner.runProcess(
                            projectDir,
                            mvnCommand,
                            null,
                            null,
                            processTimeout,
                            "processTimeout",
                            Map.of(),
                            logger);
            if (result == null) {
                return null;
            }

            if (result != 0) {
                logger.warn(
                        "Maven classpath extraction failed with exit code "
                                + result
                                + " — falling through to Stage 2");
                return null;
            }

            String content =
                    new String(Files.readAllBytes(outputFile), StandardCharsets.UTF_8).strip();
            if (content.isEmpty()) {
                return List.of();
            }

            List<Path> paths =
                    Arrays.stream(content.split(Pattern.quote(File.pathSeparator), -1))
                            .map(it -> Path.of(it))
                            .filter(it -> Files.exists(it))
                            .toList();
            logger.info("Stage 1: Maven classpath resolved — " + paths.size() + " JAR(s)");
            return paths;
        } catch (Exception e) {
            logger.warn(
                    "Maven classpath extraction threw an exception: "
                            + e.getMessage()
                            + " — falling through to Stage 2");
            return null;
        } finally {
            outputFile.toFile().delete();
        }
    }

    // ─── Gradle ──────────────────────────────────────────────────────────────

    private @Nullable List<Path> extractGradleClasspath(Path projectDir, Path rootDir) {
        Path initScript;
        try {
            initScript = Files.createTempFile("openrewrite-init-", ".gradle");
        } catch (IOException e) {
            throw Unchecked.rethrow(e);
        }
        try {
            Files.writeString(initScript, GRADLE_INIT_SCRIPT);

            String gradleCmd = ProcessRunner.resolveGradleCommand(projectDir, rootDir);
            List<String> gradleCommand =
                    List.of(
                            gradleCmd,
                            "-i",
                            "-S",
                            "--no-parallel",
                            "--no-daemon",
                            "--no-configuration-cache",
                            "printClasspathForOpenRewrite",
                            "--init-script",
                            initScript.toAbsolutePath().toString());
            logger.debug("Stage 1: running " + String.join(" ", gradleCommand));
            StringBuilder output = new StringBuilder();
            Integer result =
                    ProcessRunner.runProcess(
                            projectDir,
                            gradleCommand,
                            output,
                            null,
                            processTimeout,
                            "processTimeout",
                            Map.of(),
                            logger);
            if (result == null) {
                return null;
            }

            if (result != 0) {
                logger.warn(
                        "Gradle classpath extraction failed with exit code "
                                + result
                                + " — falling through to Stage 2");
                return null;
            }

            List<Path> paths =
                    Arrays.stream(output.toString().split("\r\n|\n|\r", -1))
                            .map(it -> it.strip())
                            .filter(it -> !it.isEmpty())
                            .map(it -> Path.of(it))
                            .filter(it -> Files.exists(it))
                            .toList();
            logger.info("Stage 1: Gradle classpath resolved — " + paths.size() + " JAR(s)");
            return paths;
        } catch (Exception e) {
            logger.warn(
                    "Gradle classpath extraction threw an exception: "
                            + e.getMessage()
                            + " — falling through to Stage 2");
            return null;
        } finally {
            initScript.toFile().delete();
        }
    }

    // ─── Compilation ─────────────────────────────────────────────────────────

    /**
     * Attempts to compile discovered build units using their build tools.
     *
     * <p>Called by {@link LstBuilder} after a successful {@link #extractClasspath} when no
     * pre-compiled class directories are found ({@code target/classes}, {@code
     * build/classes/java/main}, etc.). Compilation makes the project's own {@code .class} files
     * available on the classpath, so intra-project type references and wildcard imports within the
     * project itself resolve correctly during OpenRewrite's type-attribution phase.
     *
     * <p>Runs {@code mvn compile} for Maven units or {@code gradle classes} for Gradle units. Uses
     * each unit's wrapper ({@code mvnw} / {@code gradlew}) when present, otherwise falls back to
     * the project root wrapper.
     *
     * <p>Internal API: not part of the supported library surface.
     *
     * @return {@code true} if any unit compiles successfully; {@code false} when every unit fails
     *     or no unit is found. Never throws — failure is logged as a warning and the pipeline
     *     continues without compiled class directories.
     */
    public boolean tryCompile(Path projectDir) {
        List<BuildUnit> units = ProcessRunner.discoverBuildUnits(projectDir, logger);
        if (units.isEmpty()) {
            logger.info("No build tool detected for compilation -> skipping");
            return false;
        }

        boolean compiledAny = false;
        for (BuildUnit unit : units) {
            boolean compiled =
                    switch (unit.tool()) {
                        case MAVEN -> {
                            logger.debug(
                                    "Maven build unit found at "
                                            + unit.dir()
                                            + " -> attempting compilation");
                            yield tryMavenCompile(unit.dir(), projectDir);
                        }

                        case GRADLE -> {
                            logger.debug(
                                    "Gradle build unit found at "
                                            + unit.dir()
                                            + " -> attempting compilation");
                            yield tryGradleCompile(unit.dir(), projectDir);
                        }

                        case NONE -> false;
                    };
            compiledAny = compiledAny || compiled;
        }
        return compiledAny;
    }

    private boolean tryMavenCompile(Path projectDir, Path rootDir) {
        String mvnCmd = ProcessRunner.resolveMavenCommand(projectDir, rootDir);
        return runCompileTask(projectDir, List.of(mvnCmd, "compile"), "Maven");
    }

    private boolean tryGradleCompile(Path projectDir, Path rootDir) {
        return runCompileTask(
                projectDir,
                List.of(
                        ProcessRunner.resolveGradleCommand(projectDir, rootDir),
                        "classes",
                        "-i",
                        "-S",
                        "--no-build-cache",
                        "--no-configuration-cache"),
                "Gradle");
    }

    private boolean runCompileTask(Path projectDir, List<String> command, String toolName) {
        try {
            Integer result =
                    ProcessRunner.runProcess(
                            projectDir,
                            command,
                            null,
                            null,
                            processTimeout,
                            "processTimeout",
                            Map.of(),
                            logger);
            if (result == null) {
                return false;
            }
            if (result == 0) {
                logger.info(toolName + " compilation succeeded");
                return true;
            } else {
                logger.warn(toolName + " compilation failed with exit code " + result);
                return false;
            }
        } catch (Exception e) {
            logger.warn(toolName + " compilation threw an exception: " + e.getMessage());
            return false;
        }
    }

    // Uses tasks.register() (lazy) instead of the deprecated eager `task` syntax.
    // Uses configuration.incoming.files instead of the deprecated
    // resolvedConfiguration.resolvedArtifacts API (removed in Gradle 9 without --rerun).
    private static final String GRADLE_INIT_SCRIPT =
            """
            allprojects {
                tasks.register('printClasspathForOpenRewrite') {
                    doLast {
                        def cp = project.configurations.findByName('testRuntimeClasspath')
                            ?: project.configurations.findByName('runtimeClasspath')
                            ?: project.configurations.findByName('testCompileClasspath')
                            ?: project.configurations.findByName('compileClasspath')
                            ?: project.configurations.findByName('default')
                        cp?.incoming?.files?.each { file ->
                            if (file.name.endsWith('.jar')) {
                                println file.absolutePath
                            }
                        }
                    }
                }
            }\
            """;
}
