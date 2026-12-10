package io.github.skhokhlov.rewriterunner.lst;

import io.github.skhokhlov.rewriterunner.AetherContext;
import io.github.skhokhlov.rewriterunner.MavenCoordinates;
import io.github.skhokhlov.rewriterunner.ParseFailure;
import io.github.skhokhlov.rewriterunner.RunnerLogger;
import io.github.skhokhlov.rewriterunner.UsedExecutionStage;
import io.github.skhokhlov.rewriterunner.config.ToolConfigDefaults;
import io.github.skhokhlov.rewriterunner.lst.utils.BuildToolKind;
import io.github.skhokhlov.rewriterunner.lst.utils.BuildUnit;
import io.github.skhokhlov.rewriterunner.lst.utils.BuildUnitDiscoveryResult;
import io.github.skhokhlov.rewriterunner.lst.utils.ClasspathResolutionResult;
import io.github.skhokhlov.rewriterunner.lst.utils.GradleConfigData;
import io.github.skhokhlov.rewriterunner.lst.utils.GradleProjectData;
import io.github.skhokhlov.rewriterunner.lst.utils.ProcessRunner;
import io.github.skhokhlov.rewriterunner.lst.utils.StaticBuildFileParser;

import org.eclipse.aether.artifact.Artifact;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.resolution.ArtifactRequest;
import org.eclipse.aether.resolution.ArtifactResolutionException;
import org.eclipse.aether.resolution.ArtifactResult;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Stage 2 of the LST classpath-resolution pipeline: invoke the project's build tool as a subprocess
 * to obtain a fully-resolved dependency list, then download any missing JARs via Maven Resolver
 * (Eclipse Aether).
 *
 * <p><b>Why Stage 2?</b> Stage 1 ({@link ProjectBuildStage}) extracts the exact on-disk classpath
 * but requires the project to be fully buildable. Stage 2 runs lighter subprocess commands ({@code
 * mvn dependency:tree} / {@code gradle dependencies}) that work even when the project cannot be
 * compiled — for example when compiler plugins are missing or the source contains errors.
 *
 * <p><b>Maven projects:</b> Runs {@code mvnw dependency:tree} (or {@code mvn} when no wrapper is
 * present). The tree output is parsed to extract {@code group:artifact:version} coordinates.
 * Resolved artifacts are fetched directly (no POM traversal needed because Maven has already
 * computed the transitive closure).
 *
 * <p><b>Gradle projects:</b> Runs {@code gradle dependencies} for the root project and all declared
 * subprojects. Parsed coordinates are resolved directly via Aether. Unlike Stage 1, this does not
 * require the project to compile successfully.
 *
 * <p><b>Mixed Maven+Gradle projects:</b> Both subprocess paths are attempted and their coordinates
 * are combined before resolution.
 *
 * <p><b>Partial resolution:</b> When some dependencies cannot be downloaded (e.g. private
 * repositories, network issues), a {@link
 * org.eclipse.aether.resolution.DependencyResolutionException} is thrown with partial results.
 * Stage 2 logs a warning and returns whatever JARs were resolved. Missing types appear as {@code
 * JavaType.Unknown} in the LST rather than causing a hard failure.
 *
 * <p><b>Failure behaviour:</b> When no subprocess succeeds, capped discovery leaves some units
 * uncovered, any discovered unit fails, or Maven Resolver produces an empty result, {@link
 * #resolve} returns null, causing {@link LstBuilder} to fall through to {@link BuildFileParseStage}
 * (Stage 3).
 *
 * <p><b>Extensibility:</b> The class is {@code open} with {@code open} / {@code protected open}
 * methods so tests can subclass it to inject a fake classpath without triggering network access.
 */
public class DependencyResolutionStage implements ClasspathStage {
    private final AetherContext aetherContext;
    protected final RunnerLogger logger;
    private final Duration processTimeout;
    private final StaticBuildFileParser staticParser;
    private @Nullable Path commandRoot = null;

    /**
     * @param aetherContext Shared Maven Resolver context holding the Aether RepositorySystem,
     *     session, and configured remote repositories. Create one via {@link AetherContext#build}.
     */
    public DependencyResolutionStage(AetherContext aetherContext, RunnerLogger logger) {
        this(aetherContext, logger, ToolConfigDefaults.SUBPROCESS_RUN_TIMEOUT);
    }

    /**
     * @param aetherContext Shared Maven Resolver context holding the Aether RepositorySystem,
     *     session, and configured remote repositories. Create one via {@link AetherContext#build}.
     */
    public DependencyResolutionStage(
            AetherContext aetherContext, RunnerLogger logger, Duration processTimeout) {
        this.aetherContext = aetherContext;
        this.logger = logger;
        this.processTimeout = processTimeout;
        this.staticParser = new StaticBuildFileParser(logger);
    }

    // ─── shared Gradle dependency-line parsing ──────────────────────────────

    /**
     * Parsed result of a single Gradle dependency-tree line. Used by both {@link
     * #parseProjectDependencySegment} and {@link #parseGradleDependencyTaskOutput}.
     */
    private record GradleDepLine(
            String groupArtifact, String declaredVersion, @Nullable String resolvedVersion) {}

    /**
     * Attempts to parse a single Gradle dependency-tree line (e.g. {@code \---
     * com.google.guava:guava:32.1.2-jre} or {@code +--- foo:bar:1.0 -> 2.0}).
     *
     * <p>Returns {@code null} when the line doesn't match the expected format, or when the declared
     * version is blank or {@code "FAILED"} (unresolvable dependency).
     */
    private @Nullable GradleDepLine parseGradleDepLine(String line) {
        Matcher match = GRADLE_DEP_PATTERN.matcher(line);
        if (!match.find()) {
            return null;
        }
        String groupArtifact = match.group(1);
        String declaredVersion = match.group(2);
        // NOTE(java-port): Kotlin's groupValues[3] is "" for the non-participating optional group;
        // Java's group(3) is null. Both map to a null resolvedVersion.
        String resolvedGroup = match.group(3);
        String resolvedVersion =
                resolvedGroup != null && !resolvedGroup.isBlank() ? resolvedGroup : null;
        if (declaredVersion.isBlank() || declaredVersion.equals("FAILED")) {
            return null;
        }
        return new GradleDepLine(groupArtifact, declaredVersion, resolvedVersion);
    }

    /** Regex that matches a single Gradle dependency-tree line. */
    private static final Pattern GRADLE_DEP_PATTERN =
            Pattern.compile(
                    "^[\\s|+\\\\-]+([a-zA-Z][\\w.\\-]*:[a-zA-Z][\\w.\\-]+):([\\w.\\-]+)(?:\\s*->\\s*([\\w.\\-]+))?");

    // Lines like: [INFO] +- org.springframework:spring-core:jar:6.1.0:compile
    private static final Pattern MAVEN_DEPENDENCY_TREE_PATTERN =
            Pattern.compile(
                    "^\\[INFO\\]\\s+[\\s|+\\\\-]+([a-zA-Z][\\w.\\-]+:[a-zA-Z][\\w.\\-]+):(?:jar|war|pom|ear|zip|aar|bundle):([^:]+):(\\w+)\\s*$");

    // Match task headers like "> Task :dependencies" or "> Task :api:dependencies"
    // Captures the prefix portion (everything before ":dependencies"), e.g. ":" or ":api:"
    private static final Pattern TASK_HEADER_PATTERN =
            Pattern.compile("^> Task (:[a-zA-Z\\d:._\\-]*)dependencies", Pattern.MULTILINE);

    // Config header: e.g. "compileClasspath - Compile classpath for source set 'main'."
    // Must not start with tree chars (+, \, |, space) — those are dependency lines.
    private static final Pattern CONFIG_HEADER_PATTERN =
            Pattern.compile("^([a-zA-Z][\\w\\-]*)\\s+-\\s+.+$");

    /**
     * Best-effort: runs {@code gradle dependencies} to collect per-project configuration data for
     * {@link org.openrewrite.gradle.marker.GradleProject} marker attachment. Used by {@link
     * LstBuilder} when Stage 1 already provided the compile classpath and only marker data is still
     * needed.
     *
     * <p>Returns {@code null} when the project is not a Gradle project, when the subprocess fails,
     * or when no dependency data could be parsed.
     */
    public @Nullable Map<String, GradleProjectData> collectGradleProjectData(Path projectDir) {
        Path priorCommandRoot = commandRoot;
        commandRoot = projectDir;
        try {
            List<BuildUnit> gradleUnits =
                    ProcessRunner.discoverBuildUnits(projectDir, logger).stream()
                            .filter(it -> it.tool() == BuildToolKind.GRADLE)
                            .toList();
            if (gradleUnits.isEmpty()) {
                return null;
            }

            Map<String, GradleProjectData> merged = new LinkedHashMap<>();
            for (BuildUnit unit : gradleUnits) {
                try {
                    String rawOutput = runGradleDependenciesRawOutput(unit.dir());
                    if (rawOutput == null) {
                        continue;
                    }
                    Map<String, GradleProjectData> parsed =
                            parseGradleDependencyTaskOutputByProject(rawOutput);
                    merged.putAll(rekeyGradleProjectData(projectDir, unit.dir(), parsed));
                } catch (Exception e) {
                    logger.warn(
                            "Could not collect Gradle project data for markers from "
                                    + unit.dir()
                                    + ": "
                                    + e.getMessage());
                }
            }
            return merged.isEmpty() ? null : merged;
        } finally {
            commandRoot = priorCommandRoot;
        }
    }

    /**
     * Resolves the project's compile classpath by running subprocesses ({@code mvn dependency:tree}
     * and/or {@code gradle dependencies}) and downloading the resulting coordinates via Maven
     * Resolver.
     *
     * <p>Supports Maven-only, Gradle-only, and mixed Maven+Gradle projects, as well as projects
     * where build files live in subdirectories. Both subprocess paths are attempted and their
     * coordinates are combined before resolution.
     *
     * @return {@link io.github.skhokhlov.rewriterunner.lst.utils.ClasspathResolutionResult}
     *     containing the resolved JAR paths and, for Gradle projects where the {@code gradle
     *     dependencies} task succeeded, per-project configuration data for constructing {@link
     *     org.openrewrite.gradle.marker.GradleProject} markers. Returns null when no subprocess
     *     succeeds or resolution fails completely.
     */
    @Override
    public @Nullable ClasspathResolutionResult resolve(
            Path projectDir, List<ParseFailure> parseFailures) {
        logger.info("Stage 2: resolving dependencies via Maven Resolver");
        Path priorCommandRoot = commandRoot;
        commandRoot = projectDir;
        try {
            List<String> coords = new ArrayList<>();
            Map<String, GradleProjectData> gradleProjectData = new LinkedHashMap<>();

            BuildUnitDiscoveryResult discovery =
                    ProcessRunner.discoverBuildUnitResult(projectDir, logger);
            int completedUnits = 0;

            for (BuildUnit unit : discovery.units()) {
                switch (unit.tool()) {
                    case MAVEN -> {
                        logger.debug(
                                "Stage 2: Maven build unit at "
                                        + unit.dir()
                                        + " — running dependency:tree");
                        String rawOutput = runMavenDependencyTreeOutput(unit.dir());
                        if (rawOutput != null) {
                            completedUnits++;
                            coords.addAll(parseMavenDependencyTreeOutput(rawOutput));
                        }
                    }

                    case GRADLE -> {
                        logger.debug(
                                "Stage 2: Gradle build unit at "
                                        + unit.dir()
                                        + " — running dependencies task");
                        String rawOutput = runGradleDependenciesRawOutput(unit.dir());
                        if (rawOutput != null) {
                            completedUnits++;
                            List<String> gradleCoords = parseGradleDependencyTaskOutput(rawOutput);
                            if (!gradleCoords.isEmpty()) {
                                coords.addAll(gradleCoords);
                                Map<String, GradleProjectData> parsedData =
                                        parseGradleDependencyTaskOutputByProject(rawOutput);
                                gradleProjectData.putAll(
                                        rekeyGradleProjectData(projectDir, unit.dir(), parsedData));
                            } else {
                                logger.info("Gradle dependencies task returned no coordinates");
                            }
                        }
                    }

                    case NONE -> {}
                }
            }

            if (discovery.truncated() || completedUnits != discovery.units().size()) {
                String reason;
                if (discovery.truncated()) {
                    reason =
                            "discovery was capped at "
                                    + discovery.units().size()
                                    + " build unit(s)";
                } else {
                    reason =
                            "only "
                                    + completedUnits
                                    + "/"
                                    + discovery.units().size()
                                    + " build unit(s) completed";
                }
                logger.warn(
                        "Stage 2 did not cover the full project: "
                                + reason
                                + "; "
                                + "falling through to Stage 3");
                return null;
            }

            if (coords.isEmpty()) {
                logger.info("No dependencies found via subprocess");
                logger.warn(
                        "Stage 2 (dependency resolution) failed: no JARs resolved, "
                                + "falling through to Stage 3");
                return null;
            }

            List<Path> classpath =
                    resolveArtifactsDirectly(coords.stream().distinct().toList(), parseFailures);
            if (classpath.isEmpty()) {
                // Intentional: Gradle marker data belongs only to a winning Stage 2 result.
                logger.warn(
                        "Stage 2 (dependency resolution) failed: no JARs resolved, "
                                + "falling through to Stage 3");
                return null;
            }
            return new ClasspathResolutionResult(
                    classpath,
                    gradleProjectData.isEmpty() ? null : gradleProjectData,
                    UsedExecutionStage.DEPENDENCY_RESOLUTION);
        } catch (Exception e) {
            logger.warn("Stage 2 threw an exception: " + e.getMessage());
            return null;
        } finally {
            commandRoot = priorCommandRoot;
        }
    }

    private Map<String, GradleProjectData> rekeyGradleProjectData(
            Path rootDir, Path unitDir, Map<String, GradleProjectData> data) {
        String unitPath = gradleProjectPath(rootDir, unitDir);
        if (unitPath.equals(":")) {
            return data;
        }
        Map<String, GradleProjectData> rekeyed = new LinkedHashMap<>();
        for (Map.Entry<String, GradleProjectData> entry : data.entrySet()) {
            String projectPath = entry.getKey();
            rekeyed.put(
                    projectPath.equals(":") ? unitPath : unitPath + projectPath, entry.getValue());
        }
        return rekeyed;
    }

    private String gradleProjectPath(Path rootDir, Path projectDir) {
        if (rootDir.equals(projectDir)) {
            return ":";
        }
        String relative = rootDir.relativize(projectDir).toString().replace('\\', '/');
        StringBuilder joined = new StringBuilder(":");
        boolean first = true;
        for (String segment : relative.split(Pattern.quote("/"), -1)) {
            if (segment.isBlank()) {
                continue;
            }
            if (!first) {
                joined.append(':');
            }
            joined.append(segment);
            first = false;
        }
        return joined.toString();
    }

    /**
     * Resolves a fully-traversed coordinate list directly via {@link ArtifactRequest}, skipping POM
     * downloads. Used when {@link #runGradleDependenciesTask} returns the complete transitive
     * graph, so there is no need to re-traverse it through Maven Resolver.
     *
     * <p><b>Note:</b> This 1-arg form does <b>not</b> filter malformed coordinates. The 2-arg
     * overload performs filtering and then delegates here. Tests historically override this method
     * to stub out the Aether call.
     */
    protected List<Path> resolveArtifactsDirectly(List<String> coordinates) {
        logger.info(
                "Resolving "
                        + coordinates.size()
                        + " fully-resolved coordinates directly "
                        + "(skipping POM traversal)");
        List<ArtifactRequest> requests = new ArrayList<>();
        for (String it : coordinates) {
            requests.add(
                    new ArtifactRequest(
                            new DefaultArtifact(it), aetherContext.getRemoteRepos(), null));
        }
        try {
            List<Path> resolved = new ArrayList<>();
            for (ArtifactResult it :
                    aetherContext
                            .getSystem()
                            .resolveArtifacts(aetherContext.getSession(), requests)) {
                Artifact artifact = it.getArtifact();
                Path path = artifact != null ? artifact.getPath() : null;
                if (path != null) {
                    resolved.add(path);
                }
            }
            return resolved;
        } catch (ArtifactResolutionException e) {
            List<Path> partial = new ArrayList<>();
            for (ArtifactResult it : e.getResults()) {
                Artifact artifact = it.getArtifact();
                Path path = artifact != null ? artifact.getPath() : null;
                if (path != null) {
                    partial.add(path);
                }
            }
            return handlePartialResolution(partial, e.getMessage());
        }
    }

    /**
     * Filter {@code coordinates} through {@link MavenCoordinates#tryParse} before delegating to the
     * 1-arg {@link #resolveArtifactsDirectly(List)}, so malformed coords (e.g. illegal URI chars
     * from a corrupted {@code mvn dependency:tree} line) no longer abort the entire stage. Each
     * skipped coord is appended to {@code parseFailures} with {@code parser =
     * "DependencyResolutionStage"}.
     */
    protected List<Path> resolveArtifactsDirectly(
            List<String> coordinates, List<ParseFailure> parseFailures) {
        List<String> good = new ArrayList<>();
        List<String> bad = new ArrayList<>();
        for (String it : coordinates) {
            if (MavenCoordinates.tryParse(it) != null) {
                good.add(it);
            } else {
                bad.add(it);
            }
        }
        for (String coord : bad) {
            logger.warn(
                    "Stage 2: skipping malformed Maven coordinate '"
                            + coord
                            + "' (illegal URI character)");
            parseFailures.add(
                    new ParseFailure(
                            coord, "illegal Maven coordinate", "DependencyResolutionStage"));
        }
        return good.isEmpty() ? List.of() : resolveArtifactsDirectly(good);
    }

    private List<Path> handlePartialResolution(List<Path> partial, @Nullable String errorMessage) {
        String firstError = null;
        if (errorMessage != null) {
            for (String line : errorMessage.split("\r\n|\n|\r", -1)) {
                if (!line.isBlank()) {
                    firstError = line;
                    break;
                }
            }
        }
        if (!partial.isEmpty()) {
            logger.warn(
                    "Partial classpath resolution "
                            + "("
                            + partial.size()
                            + " JAR(s); some deps missing): "
                            + firstError);
            return partial;
        } else {
            logger.warn("Could not resolve project classpath: " + firstError);
            return List.of();
        }
    }

    // ─── Maven subprocess ─────────────────────────────────────────────────────

    /**
     * Runs {@code mvn dependency:tree} (using {@code mvnw} wrapper when present) and returns the
     * raw stdout output, or {@code null} on failure (non-zero exit, process error, or timeout).
     */
    protected @Nullable String runMavenDependencyTreeOutput(Path projectDir) {
        Path root = commandRoot;
        String mvnCmd =
                ProcessRunner.resolveMavenCommand(projectDir, root != null ? root : projectDir);
        StringBuilder output = new StringBuilder();
        Integer result =
                ProcessRunner.runProcess(
                        projectDir,
                        List.of(mvnCmd, "dependency:tree"),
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
            logger.warn("Maven dependency:tree failed with exit code " + result);
            return null;
        }
        return output.toString();
    }

    /**
     * Parses the text output of {@code mvn dependency:tree} and extracts {@code
     * group:artifact:version} coordinates.
     *
     * <p>Handles standard tree output lines such as:
     *
     * <pre>{@code
     * [INFO] +- org.springframework:spring-core:jar:6.1.0:compile
     * [INFO] \- com.fasterxml.jackson.core:jackson-databind:jar:2.16.0:compile
     * }</pre>
     *
     * <p>Includes {@code compile}, {@code provided}, and {@code test} scopes for correct
     * OpenRewrite type resolution (test sources need test deps; provided deps supply compile-time
     * types). Excludes {@code runtime} and {@code system} scopes — consistent with Stage 3.
     *
     * <p>Internal API: not part of the supported library surface.
     *
     * @return Deduplicated list of {@code groupId:artifactId:version} coordinates.
     */
    public final List<String> parseMavenDependencyTreeOutput(String output) {
        Set<String> coordinates = new LinkedHashSet<>();
        for (String line : output.split("\r\n|\n|\r", -1)) {
            Matcher match = MAVEN_DEPENDENCY_TREE_PATTERN.matcher(line);
            if (!match.find()) {
                continue;
            }
            String groupArtifact = match.group(1);
            String version = match.group(2);
            String scope = match.group(3);
            if (!version.isBlank()
                    && !version.equals("FAILED")
                    && !List.of("runtime", "system").contains(scope)) {
                coordinates.add(groupArtifact + ":" + version);
            }
        }
        return new ArrayList<>(coordinates);
    }

    // ─── Gradle dependency resolution ─────────────────────────────────────────

    /**
     * Runs {@code gradle dependencies} for the root project and all declared subprojects, then
     * parses the resolved dependency tree to extract coordinates.
     *
     * <p>Returns the list of resolved coordinates, or null if the task cannot be run (no Gradle
     * wrapper, non-zero exit, or no coordinates found in the output).
     */
    protected @Nullable List<String> runGradleDependenciesTask(Path projectDir) {
        String rawOutput = runGradleDependenciesRawOutput(projectDir);
        if (rawOutput == null) {
            return null;
        }
        List<String> coords = parseGradleDependencyTaskOutput(rawOutput);
        if (coords.isEmpty()) {
            logger.info("Gradle dependencies task returned no coordinates");
            return null;
        }
        return coords;
    }

    /**
     * Runs the {@code gradle dependencies} task and returns the raw stdout output, or null on
     * failure.
     *
     * <p>Separated from {@link #runGradleDependenciesTask} so that {@link #resolve} can parse the
     * output both for the flat coordinates list (via {@link #parseGradleDependencyTaskOutput}) and
     * for per-project data (via {@link #parseGradleDependencyTaskOutputByProject}).
     */
    protected @Nullable String runGradleDependenciesRawOutput(Path projectDir) {
        Path root = commandRoot;
        String gradleCmd =
                ProcessRunner.resolveGradleCommand(projectDir, root != null ? root : projectDir);
        List<String> subprojects = staticParser.discoverSubprojects(projectDir);
        String joinedSubprojects = String.join(", ", subprojects);
        logger.debug(
                "Stage 2: discovered "
                        + subprojects.size()
                        + " subproject(s): "
                        + (joinedSubprojects.isEmpty() ? "(none)" : joinedSubprojects));
        // Build task list: root 'dependencies' + ':sub:dependencies' for each subproject.
        List<String> tasks = new ArrayList<>();
        tasks.add("dependencies");
        for (String it : subprojects) {
            tasks.add(it + ":dependencies");
        }

        StringBuilder output = new StringBuilder();
        List<String> command =
                new ArrayList<>(
                        List.of(
                                gradleCmd,
                                "-i",
                                "-S",
                                "--no-parallel",
                                "--no-daemon",
                                "--no-configuration-cache"));
        command.addAll(tasks);
        Integer result =
                ProcessRunner.runProcess(
                        projectDir,
                        command,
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
            logger.warn("Gradle dependencies task failed with exit code " + result);
            return null;
        }

        String rawOutput = output.toString();
        int subprojectCount = subprojects.size();
        logger.info(
                "Gradle dependencies task succeeded (root + "
                        + subprojectCount
                        + " subproject(s))");
        return rawOutput;
    }

    /**
     * Parses the text output of {@code gradle dependencies} into a map of Gradle project path →
     * {@link GradleProjectData} containing per-configuration dependency info.
     *
     * <p>Splits the output at {@code > Task :<path>:dependencies} boundaries to extract per-project
     * configuration data. The root project maps to {@code ":"}.
     *
     * <p>Internal API: not part of the supported library surface.
     */
    public final Map<String, GradleProjectData> parseGradleDependencyTaskOutputByProject(
            String output) {
        List<MatchResult> matches = new ArrayList<>();
        Matcher matcher = TASK_HEADER_PATTERN.matcher(output);
        while (matcher.find()) {
            matches.add(matcher.toMatchResult());
        }

        if (matches.isEmpty()) {
            // No task headers present — treat the whole output as the root project
            Map<String, GradleProjectData> single = new LinkedHashMap<>();
            single.put(":", parseProjectDependencySegment(output));
            return single;
        }

        Map<String, GradleProjectData> result = new LinkedHashMap<>();
        for (int index = 0; index < matches.size(); index++) {
            MatchResult match = matches.get(index);
            // prefix = ":" for root ("> Task :dependencies"), ":api:" for "> Task
            // :api:dependencies"
            String prefix = match.group(1);
            int prefixEnd = prefix.length();
            while (prefixEnd > 0 && prefix.charAt(prefixEnd - 1) == ':') {
                prefixEnd--;
            }
            String trimmedPrefix = prefix.substring(0, prefixEnd);
            String projectPath = trimmedPrefix.isEmpty() ? ":" : trimmedPrefix;
            int segmentStart = match.end();
            int segmentEnd;
            if (index + 1 < matches.size()) {
                segmentEnd = matches.get(index + 1).start();
            } else {
                segmentEnd = output.length();
            }
            String segment = output.substring(segmentStart, segmentEnd);
            result.put(projectPath, parseProjectDependencySegment(segment));
        }
        return result;
    }

    /**
     * Parses a single project's dependency task output segment into {@link GradleProjectData}. Each
     * configuration block (header line + dependency tree) becomes a {@link
     * io.github.skhokhlov.rewriterunner.lst.utils.GradleConfigData}.
     */
    private GradleProjectData parseProjectDependencySegment(String segment) {
        Map<String, GradleConfigData> configurationsByName = new LinkedHashMap<>();
        String currentConfig = null;
        List<String> requestedDeps = new ArrayList<>();
        List<String> resolvedDeps = new ArrayList<>();

        for (String line : segment.split("\r\n|\n|\r", -1)) {
            String trimmed = line.stripLeading();
            // Config headers don't start with tree characters
            if (!trimmed.startsWith("+")
                    && !trimmed.startsWith("\\")
                    && !trimmed.startsWith("|")
                    && !trimmed.startsWith(" ")) {
                Matcher configMatch = CONFIG_HEADER_PATTERN.matcher(line);
                if (configMatch.find()) {
                    flushConfig(configurationsByName, currentConfig, requestedDeps, resolvedDeps);
                    currentConfig = configMatch.group(1);
                    requestedDeps.clear();
                    resolvedDeps.clear();
                    continue;
                }
            }

            GradleDepLine depLine = parseGradleDepLine(line);
            if (depLine == null) {
                continue;
            }
            requestedDeps.add(depLine.groupArtifact() + ":" + depLine.declaredVersion());
            String resolvedVersion = depLine.resolvedVersion();
            resolvedDeps.add(
                    depLine.groupArtifact()
                            + ":"
                            + (resolvedVersion != null
                                    ? resolvedVersion
                                    : depLine.declaredVersion()));
        }
        flushConfig(configurationsByName, currentConfig, requestedDeps, resolvedDeps);

        return new GradleProjectData(configurationsByName, List.of());
    }

    // NOTE(java-port): the Kotlin local function `flushConfig()` closed over the mutable locals of
    // parseProjectDependencySegment; Java lambdas cannot capture them, so they are passed in.
    private static void flushConfig(
            Map<String, GradleConfigData> configurationsByName,
            @Nullable String currentConfig,
            List<String> requestedDeps,
            List<String> resolvedDeps) {
        String config = currentConfig;
        if (config == null) {
            return;
        }
        configurationsByName.put(
                config,
                new GradleConfigData(
                        new ArrayList<>(requestedDeps), new ArrayList<>(resolvedDeps)));
    }

    /**
     * Parses the text output of {@code gradle dependencies} and extracts {@code
     * group:artifact:version} coordinates.
     *
     * <p>Handles resolved version overrides ({@code 1.0 -> 2.0}) by using the final resolved
     * version. Deduplicates results.
     *
     * <p>Only includes dependencies from compile-time configurations (e.g. {@code
     * compileClasspath}, {@code testCompileClasspath}, {@code implementation}, {@code
     * testImplementation}). Runtime-only configurations ({@code runtimeClasspath}, {@code
     * testRuntimeClasspath}, {@code runtimeOnly}, {@code testRuntimeOnly}) are skipped so that the
     * resulting classpath matches the compile-time view required for OpenRewrite type resolution —
     * consistent with Stage 3.
     *
     * <p>Internal API: not part of the supported library surface.
     */
    public final List<String> parseGradleDependencyTaskOutput(String output) {
        Set<String> coordinates = new LinkedHashSet<>();
        // Start in "include" mode — lines before the first config header belong to no
        // named configuration (task header lines, blank lines) and are harmless to skip.
        boolean inCompileConfig = false;
        for (String line : output.split("\r\n|\n|\r", -1)) {
            // Configuration headers do not start with tree-drawing characters.
            if (!line.startsWith(" ")
                    && !line.startsWith("+")
                    && !line.startsWith("\\")
                    && !line.startsWith("|")) {
                Matcher configMatch = CONFIG_HEADER_PATTERN.matcher(line);
                if (configMatch.find()) {
                    inCompileConfig = isCompileTimeConfiguration(configMatch.group(1));
                    continue;
                }
            }
            if (!inCompileConfig) {
                continue;
            }
            GradleDepLine depLine = parseGradleDepLine(line);
            if (depLine == null) {
                continue;
            }
            String version =
                    depLine.resolvedVersion() != null
                            ? depLine.resolvedVersion()
                            : depLine.declaredVersion();
            coordinates.add(depLine.groupArtifact() + ":" + version);
        }
        return new ArrayList<>(coordinates);
    }

    /**
     * Returns true if {@code name} is a compile-time Gradle configuration whose dependencies belong
     * on the compile classpath used for OpenRewrite type resolution.
     *
     * <p>Excludes runtime-only configurations (e.g. {@code runtimeClasspath}, {@code runtimeOnly},
     * {@code testRuntimeClasspath}, {@code testRuntimeOnly}) whose dependencies are not available
     * at compile time.
     */
    private boolean isCompileTimeConfiguration(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        // A configuration is runtime-only when "runtime" appears in its name but
        // "compile" does not (e.g. runtimeClasspath, testRuntimeOnly).
        return !(lower.contains("runtime") && !lower.contains("compile"));
    }
}
