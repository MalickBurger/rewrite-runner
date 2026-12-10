package io.github.skhokhlov.rewriterunner.lst.utils;

import io.github.skhokhlov.rewriterunner.RunnerLogger;
import io.github.skhokhlov.rewriterunner.config.ToolConfigDefaults;

import org.jspecify.annotations.Nullable;
import org.openrewrite.SourceFile;
import org.openrewrite.gradle.marker.GradleDependencyConfiguration;
import org.openrewrite.gradle.marker.GradleProject;
import org.openrewrite.marker.BuildTool;
import org.openrewrite.marker.GitProvenance;
import org.openrewrite.marker.OperatingSystemProvenance;
import org.openrewrite.marker.ci.BuildEnvironment;
import org.openrewrite.maven.tree.Dependency;
import org.openrewrite.maven.tree.GroupArtifactVersion;
import org.openrewrite.maven.tree.MavenRepository;
import org.openrewrite.maven.tree.ResolvedDependency;
import org.openrewrite.maven.tree.ResolvedGroupArtifactVersion;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Builds provenance and build-tool markers that are attached to every parsed {@link
 * org.openrewrite.SourceFile}.
 *
 * <p>Covers:
 *
 * <ul>
 *   <li>{@link org.openrewrite.marker.ci.BuildEnvironment} — CI/CD environment info (GitHub
 *       Actions, Jenkins, etc.)
 *   <li>{@link org.openrewrite.marker.GitProvenance} — git remote/branch/commit metadata
 *   <li>{@link org.openrewrite.marker.OperatingSystemProvenance} — current OS info
 *   <li>{@link org.openrewrite.marker.BuildTool} — Maven or Gradle version
 *   <li>{@link org.openrewrite.gradle.marker.GradleProject} — per-build-file Gradle project
 *       descriptor (group, name, version, configs)
 * </ul>
 *
 * <p>Internal API: not part of the supported library surface.
 */
public final class MarkerFactory {
    // NOTE(java-port): the private top-level `defaultProcessRunner` of MarkerFactory.kt. The Kotlin
    // lambda left captureOutput and env at their defaults (null and an empty map).
    private static final ProcessRunner DEFAULT_PROCESS_RUNNER =
            (workDir, command, captureStdout, timeout, name, log) ->
                    ProcessRunner.runProcess(
                            workDir, command, captureStdout, null, timeout, name, Map.of(), log);

    private static final Pattern MAVEN_VERSION_PATTERN = Pattern.compile("Apache Maven ([\\d.]+)");
    private static final Pattern GROUP_PATTERN =
            Pattern.compile("(?:^|\\n)\\s*group\\s*[=:]\\s*[\"']([^\"']+)[\"']");
    private static final Pattern VERSION_PATTERN =
            Pattern.compile("(?:^|\\n)\\s*version\\s*[=:]\\s*[\"']([^\"']+)[\"']");
    private static final Pattern ROOT_PROJECT_NAME_PATTERN =
            Pattern.compile("rootProject\\.name\\s*[=:]\\s*[\"']([^\"']+)[\"']");

    private final RunnerLogger logger;
    private final StaticBuildFileParser staticParser;
    private final VersionDetector versionDetector;

    private final Duration processTimeout;

    private final ProcessRunner processRunner;
    private final Duration metadataProbeTimeout;

    public MarkerFactory(
            RunnerLogger logger,
            StaticBuildFileParser staticParser,
            VersionDetector versionDetector,
            Duration processTimeout) {
        this(logger, staticParser, versionDetector, processTimeout, DEFAULT_PROCESS_RUNNER);
    }

    public MarkerFactory(
            RunnerLogger logger,
            StaticBuildFileParser staticParser,
            VersionDetector versionDetector,
            ProcessRunner processRunner) {
        this(
                logger,
                staticParser,
                versionDetector,
                ToolConfigDefaults.SUBPROCESS_RUN_TIMEOUT,
                processRunner);
    }

    public MarkerFactory(
            RunnerLogger logger,
            StaticBuildFileParser staticParser,
            VersionDetector versionDetector,
            Duration processTimeout,
            ProcessRunner processRunner) {
        this.logger = logger;
        this.staticParser = staticParser;
        this.versionDetector = versionDetector;
        this.processTimeout = processTimeout;
        this.processRunner = processRunner;
        // Kotlin's minOf(a, b) for Comparable: `if (a <= b) a else b`.
        Duration probeCap = Duration.ofSeconds(5);
        this.metadataProbeTimeout =
                processTimeout.compareTo(probeCap) <= 0 ? processTimeout : probeCap;
    }

    public @Nullable BuildEnvironment buildEnvironment() {
        try {
            return BuildEnvironment.build(key -> System.getenv(key));
        } catch (Exception e) {
            logger.debug("BuildEnvironment unavailable: " + e.getMessage());
            return null;
        }
    }

    public @Nullable GitProvenance gitProvenance(
            Path projectDir, @Nullable BuildEnvironment buildEnv) {
        try {
            return GitProvenance.fromProjectDirectory(projectDir, buildEnv);
        } catch (Exception e) {
            logger.debug("Git provenance unavailable: " + e.getMessage());
            return null;
        }
    }

    public OperatingSystemProvenance operatingSystem() {
        return OperatingSystemProvenance.current();
    }

    /**
     * Detects the build tool type and version for attaching a {@link
     * org.openrewrite.marker.BuildTool} marker. Returns null when no build tool is found at {@code
     * projectDir}.
     */
    public @Nullable BuildTool detectBuildToolMarker(Path projectDir) {
        return switch (ProcessRunner.detectBuildTool(projectDir, logger)) {
            case GRADLE -> {
                String detected = detectGradleWrapperVersion(projectDir);
                String version = detected != null ? detected : "unknown";
                yield new BuildTool(UUID.randomUUID(), BuildTool.Type.Gradle, version);
            }

            case MAVEN -> {
                String version = detectMavenVersion(projectDir);
                yield new BuildTool(UUID.randomUUID(), BuildTool.Type.Maven, version);
            }

            case NONE -> null;
        };
    }

    /**
     * Attaches a {@link org.openrewrite.gradle.marker.GradleProject} marker to {@code sf} when
     * {@code resolutionResult} contains project data for the build file's Gradle project path.
     * Returns {@code sf} unchanged when data is unavailable.
     */
    public SourceFile addGradleProjectMarker(
            SourceFile sf, Path projectDir, ClasspathResolutionResult resolutionResult) {
        Map<String, GradleProjectData> gradleProjectData = resolutionResult.gradleProjectData();
        if (gradleProjectData == null) {
            return sf;
        }
        Path buildFile = projectDir.resolve(sf.getSourcePath());
        String projectPath =
                resolveGradleProjectPath(buildFile, projectDir, gradleProjectData.keySet());
        GradleProjectData projectData = gradleProjectData.get(projectPath);
        if (projectData == null) {
            return sf;
        }
        Path projectDirectory = resolveProjectDirectory(projectDir, projectPath);
        GradleProject marker =
                buildGradleProjectMarker(projectPath, projectDir, projectDirectory, projectData);
        return sf.withMarkers(sf.getMarkers().addIfAbsent(marker));
    }

    private @Nullable String detectGradleWrapperVersion(Path projectDir) {
        return versionDetector.parseGradleVersionFromWrapper(
                projectDir.resolve("gradle/wrapper/gradle-wrapper.properties"));
    }

    private String detectMavenVersion(Path projectDir) {
        try {
            String mvnCmd = ProcessRunner.resolveMavenCommand(projectDir);
            StringBuilder output = new StringBuilder();
            Integer result =
                    processRunner.run(
                            projectDir,
                            List.of(mvnCmd, "--version"),
                            output,
                            metadataProbeTimeout,
                            "processTimeout",
                            logger);
            if (result != null && result == 0) {
                String version = findGroup1(MAVEN_VERSION_PATTERN, output.toString());
                return version != null ? version : "unknown";
            } else {
                return "unknown";
            }
        } catch (Exception e) {
            return "unknown";
        }
    }

    /**
     * Maps a build file path to a Gradle project path (e.g. {@code ":"} for root, {@code ":api"}
     * for a subproject whose build file is at {@code api/build.gradle}).
     */
    private String resolveGradleProjectPath(
            Path buildFile, Path projectDir, Set<String> availablePaths) {
        Path parent = buildFile.getParent();
        String parentDir =
                parent != null ? projectDir.relativize(parent).toString().replace('\\', '/') : "";
        for (String path : availablePaths) {
            if (trimStartColons(path).replace(':', '/').equals(parentDir)) {
                return path;
            }
        }
        return ":";
    }

    /**
     * Constructs a {@link org.openrewrite.gradle.marker.GradleProject} marker from the given {@code
     * projectPath} and {@code projectData}.
     */
    private GradleProject buildGradleProjectMarker(
            String projectPath,
            Path projectDir,
            Path projectDirectory,
            GradleProjectData projectData) {
        String name = resolveProjectName(projectPath, projectDir);
        @Nullable String buildText;
        try {
            Path buildFile = ProcessRunner.findBuildFile(projectDirectory);
            buildText = buildFile != null ? readText(buildFile.toFile()) : null;
        } catch (Exception e) {
            buildText = null;
        }
        String groupMatch = buildText != null ? findGroup1(GROUP_PATTERN, buildText) : null;
        String group = groupMatch != null ? groupMatch : "";
        String versionMatch = buildText != null ? findGroup1(VERSION_PATTERN, buildText) : null;
        String version = versionMatch != null ? versionMatch : "unspecified";

        Set<String> standardResolvable =
                Set.of(
                        "compileClasspath",
                        "runtimeClasspath",
                        "testCompileClasspath",
                        "testRuntimeClasspath");

        Map<String, GradleDependencyConfiguration> nameToConfiguration = new LinkedHashMap<>();
        for (Map.Entry<String, GradleConfigData> entry :
                projectData.configurationsByName().entrySet()) {
            String configName = entry.getKey();
            GradleConfigData configData = entry.getValue();
            nameToConfiguration.put(
                    configName,
                    mapDependencyConfiguration(configName, configData, standardResolvable));
        }

        // Repository URLs come from static build-file parsing.
        // Stage-2 GradleProjectData.repositoryUrls is not currently populated.
        List<String> repoUrls = staticParser.parseRepositoryUrls(projectDirectory, buildText);
        List<MavenRepository> repos = new ArrayList<>();
        for (String url : repoUrls) {
            repos.add(MavenRepository.builder().uri(url).knownToExist(true).build());
        }

        return GradleProject.builder()
                .group(group.isEmpty() ? null : group)
                .name(name)
                .version(version.isEmpty() ? null : version)
                .path(projectPath)
                .mavenRepositories(repos)
                .nameToConfiguration(nameToConfiguration)
                .build();
    }

    private Path resolveProjectDirectory(Path projectDir, String projectPath) {
        if (projectPath.equals(":")) {
            return projectDir;
        } else {
            return projectDir.resolve(trimStartColons(projectPath).replace(':', '/'));
        }
    }

    private String resolveProjectName(String projectPath, Path projectDir) {
        if (projectPath.equals(":")) {
            String settingsName = readSettingsProjectName(projectDir);
            return settingsName != null ? settingsName : projectDir.getFileName().toString();
        }
        int lastColon = projectPath.lastIndexOf(':');
        String afterLastColon =
                lastColon == -1 ? projectPath : projectPath.substring(lastColon + 1);
        return afterLastColon.isEmpty() ? projectDir.getFileName().toString() : afterLastColon;
    }

    private GradleDependencyConfiguration mapDependencyConfiguration(
            String configName, GradleConfigData configData, Set<String> standardResolvable) {
        List<Dependency> requested = toRequestedDependencies(configData.requested());
        List<ResolvedDependency> directResolved =
                toDirectResolvedDependencies(configData.resolved(), requested);
        return GradleDependencyConfiguration.builder()
                .name(configName)
                .description(null)
                .isTransitive(true)
                .isCanBeResolved(standardResolvable.contains(configName))
                .isCanBeConsumed(false)
                .isCanBeDeclared(true)
                .extendsFrom(List.of())
                .requested(requested)
                .directResolved(directResolved)
                .exceptionType(null)
                .message(null)
                .constraints(List.of())
                .attributes(Map.of())
                .build();
    }

    private List<Dependency> toRequestedDependencies(List<String> coordinates) {
        List<Dependency> dependencies = new ArrayList<>();
        for (String coord : coordinates) {
            Coordinate parsed = parseCoordinate(coord);
            if (parsed != null) {
                dependencies.add(
                        Dependency.builder()
                                .gav(
                                        new GroupArtifactVersion(
                                                parsed.group(),
                                                parsed.artifact(),
                                                parsed.version()))
                                .build());
            }
        }
        return dependencies;
    }

    private List<ResolvedDependency> toDirectResolvedDependencies(
            List<String> resolvedCoordinates, List<Dependency> requested) {
        Map<String, Dependency> requestedByGa = new LinkedHashMap<>();
        for (Dependency it : requested) {
            requestedByGa.put(it.getGroupId() + ":" + it.getArtifactId(), it);
        }
        List<ResolvedDependency> resolved = new ArrayList<>();
        for (String coord : resolvedCoordinates) {
            Coordinate parsed = parseCoordinate(coord);
            if (parsed == null) {
                continue;
            }
            String group = parsed.group();
            String artifact = parsed.artifact();
            String version = parsed.version();
            Dependency requestedDependency = requestedByGa.get(group + ":" + artifact);
            if (requestedDependency == null) {
                requestedDependency =
                        Dependency.builder()
                                .gav(new GroupArtifactVersion(group, artifact, version))
                                .build();
            }
            resolved.add(
                    ResolvedDependency.builder()
                            .repository(null)
                            .gav(
                                    new ResolvedGroupArtifactVersion(
                                            null, group, artifact, version, null))
                            .requested(requestedDependency)
                            .dependencies(List.of())
                            .licenses(List.of())
                            .type(null)
                            .classifier(null)
                            .optional(null)
                            .depth(0)
                            .effectiveExclusions(List.of())
                            .build());
        }
        return resolved;
    }

    /** NOTE(java-port): replaces Kotlin's {@code Triple<String, String, String>}. */
    private record Coordinate(String group, String artifact, String version) {}

    private @Nullable Coordinate parseCoordinate(String coord) {
        String[] parts = coord.split(Pattern.quote(":"), 3);
        if (parts.length != 3) {
            return null;
        }
        String group = parts[0].strip();
        String artifact = parts[1].strip();
        String version = parts[2].strip();
        if (group.isEmpty() || artifact.isEmpty() || version.isEmpty()) {
            return null;
        }
        return new Coordinate(group, artifact, version);
    }

    /** Reads {@code rootProject.name} from {@code settings.gradle(.kts)}. */
    private @Nullable String readSettingsProjectName(Path projectDir) {
        try {
            Path settingsFile = ProcessRunner.findSettingsFile(projectDir);
            if (settingsFile == null) {
                return null;
            }
            String text = readText(settingsFile.toFile());
            return findGroup1(ROOT_PROJECT_NAME_PATTERN, text);
        } catch (Exception e) {
            return null;
        }
    }

    /** Kotlin's {@code trimStart(':')}. */
    private static String trimStartColons(String value) {
        int start = 0;
        while (start < value.length() && value.charAt(start) == ':') {
            start++;
        }
        return value.substring(start);
    }

    /** Kotlin's {@code Regex.find(input)?.groupValues?.get(1)}. */
    private static @Nullable String findGroup1(Pattern pattern, String input) {
        Matcher matcher = pattern.matcher(input);
        if (!matcher.find()) {
            return null;
        }
        String value = matcher.group(1);
        return value != null ? value : "";
    }

    /**
     * Kotlin's {@code File.readText()}: reads through a {@link FileInputStream} and decodes UTF-8
     * leniently.
     */
    private static String readText(File file) throws IOException {
        try (InputStream input = new FileInputStream(file)) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
