package io.github.skhokhlov.rewriterunner.lst;

import io.github.skhokhlov.rewriterunner.AetherContext;
import io.github.skhokhlov.rewriterunner.MavenCoordinates;
import io.github.skhokhlov.rewriterunner.ParseFailure;
import io.github.skhokhlov.rewriterunner.RunnerLogger;
import io.github.skhokhlov.rewriterunner.UsedExecutionStage;
import io.github.skhokhlov.rewriterunner.lst.utils.ClasspathResolutionResult;
import io.github.skhokhlov.rewriterunner.lst.utils.FileCollector;
import io.github.skhokhlov.rewriterunner.lst.utils.ProcessRunner;
import io.github.skhokhlov.rewriterunner.lst.utils.StaticBuildFileParser;

import org.apache.maven.model.Model;
import org.apache.maven.model.io.xpp3.MavenXpp3Reader;
import org.eclipse.aether.artifact.Artifact;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.collection.CollectRequest;
import org.eclipse.aether.graph.Dependency;
import org.eclipse.aether.resolution.ArtifactResult;
import org.eclipse.aether.resolution.DependencyRequest;
import org.eclipse.aether.resolution.DependencyResolutionException;
import org.eclipse.aether.resolution.DependencyResult;
import org.eclipse.aether.util.filter.ScopeDependencyFilter;
import org.jspecify.annotations.Nullable;

import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Stage 3 of the LST classpath-resolution pipeline: parse build descriptors statically (no
 * subprocess) and resolve declared dependencies via full POM traversal using Maven Resolver
 * (Eclipse Aether).
 *
 * <p><b>Why Stage 3?</b> Stage 2 ({@link DependencyResolutionStage}) requires the build tool to be
 * available as a subprocess. Stage 3 is the fallback when Stage 2 fails — for example, when
 * Maven/Gradle is not installed, when subprocess invocations time out, or when the project has an
 * incomplete build setup.
 *
 * <p><b>How it works:</b>
 *
 * <ol>
 *   <li>Build files ({@code pom.xml}, {@code build.gradle}, {@code build.gradle.kts}) are parsed
 *       statically via {@link io.github.skhokhlov.rewriterunner.lst.utils.StaticBuildFileParser} to
 *       extract {@code groupId:artifactId:version} coordinates.
 *   <li>All coordinates are passed to {@link #resolveWithPomTraversal} for full POM traversal,
 *       applying Maven conflict resolution (nearest-wins) across the full transitive graph.
 * </ol>
 *
 * <p><b>Maven projects:</b> Discovers all {@code pom.xml} files (root, declared {@code <modules>},
 * and subdirectories up to depth 3 for projects without a root aggregator POM) and collects their
 * declared dependencies.
 *
 * <p><b>Gradle projects:</b> Delegates to {@link
 * io.github.skhokhlov.rewriterunner.lst.utils.StaticBuildFileParser#parseGradleDependenciesStatically},
 * which handles multi-module projects via {@code settings.gradle} discovery and version catalogs
 * under {@code gradle/*.versions.toml}.
 *
 * <p><b>Mixed Maven+Gradle projects:</b> Both paths are attempted and coordinates combined.
 *
 * <p><b>Failure behaviour:</b> When no coordinates are found, returns an empty list, causing {@link
 * LstBuilder} to fall through to {@link LocalRepositoryStage} (Stage 4).
 *
 * <p><b>Extensibility:</b> The class is {@code open} with {@code open} methods so tests can
 * subclass it to intercept resolution calls without triggering network access.
 */
public class BuildFileParseStage implements ClasspathStage {
    private static final int FALLBACK_DESCRIPTOR_DIR_DEPTH = 3;

    // Descriptor files live inside the build-unit directory, so include one extra file level.
    private static final int FALLBACK_DESCRIPTOR_FILE_WALK_DEPTH =
            FALLBACK_DESCRIPTOR_DIR_DEPTH + 1;

    private final AetherContext aetherContext;
    private final RunnerLogger logger;
    private final Set<String> descriptorDiscoveryExcludedDirNames;
    private final StaticBuildFileParser staticParser;

    public BuildFileParseStage(AetherContext aetherContext, RunnerLogger logger) {
        this.aetherContext = aetherContext;
        this.logger = logger;
        Set<String> excludedDirNames = new LinkedHashSet<>(FileCollector.DEFAULT_EXCLUDED_DIRS);
        excludedDirNames.add("bin");
        this.descriptorDiscoveryExcludedDirNames = excludedDirNames;
        this.staticParser = new StaticBuildFileParser(logger);
    }

    /**
     * Parses build descriptors statically and resolves declared dependencies via POM traversal.
     *
     * @return Resolved JAR paths, or null when no build files are found or resolution produces no
     *     results.
     */
    @Override
    public @Nullable ClasspathResolutionResult resolve(
            Path projectDir, List<ParseFailure> parseFailures) {
        logger.info("Stage 3: resolving via static build file parse + POM traversal");
        try {
            List<String> coords = gatherAllCoordinates(projectDir);
            if (coords.isEmpty()) {
                logger.info("Stage 3: no coordinates found in build descriptors");
                logger.warn("Stage 3 failed — falling through to Stage 4");
                return null;
            }
            List<String> effective = filterMalformed(coords, parseFailures);
            if (effective.isEmpty()) {
                logger.warn("Stage 3 failed — falling through to Stage 4");
                return null;
            }
            logger.debug(
                    "Stage 3: resolving " + effective.size() + " coordinate(s) via POM traversal");
            List<Path> classpath = resolveWithPomTraversal(effective);
            if (classpath.isEmpty()) {
                logger.warn("Stage 3 failed — falling through to Stage 4");
                return null;
            }
            logger.info("Stage 3 succeeded: " + classpath.size() + " JAR(s)");
            return new ClasspathResolutionResult(classpath, null, UsedExecutionStage.DIRECT_PARSE);
        } catch (Exception e) {
            logger.warn("Stage 3 threw: " + e.getMessage());
            return null;
        }
    }

    private List<String> filterMalformed(
            List<String> coordinates, List<ParseFailure> parseFailures) {
        List<String> good = new ArrayList<>();
        for (String coord : coordinates) {
            if (MavenCoordinates.tryParse(coord) != null) {
                good.add(coord);
            } else {
                logger.warn(
                        "Stage 3: skipping malformed Maven coordinate '"
                                + coord
                                + "' (illegal URI character)");
                parseFailures.add(
                        new ParseFailure(coord, "illegal Maven coordinate", "BuildFileParseStage"));
            }
        }
        return good;
    }

    /**
     * Collects {@code groupId:artifactId:version} coordinates from all build files found under
     * {@code projectDir} (Maven + Gradle), deduplicated.
     *
     * <p>Open for tests so the malformed-coordinate filter in {@link #resolve} can be exercised
     * without crafting build files that bypass the static parser's regex.
     *
     * <p>Internal API: not part of the supported library surface.
     */
    public List<String> gatherAllCoordinates(Path projectDir) {
        List<String> coords = new ArrayList<>();

        // Maven: find all pom.xml files (root + modules + subdirs)
        coords.addAll(discoverAndParseMavenPoms(projectDir));

        // Gradle: static parse of root + subprojects + version catalogs
        if (ProcessRunner.hasBuildGradle(projectDir)) {
            // Root has a build file: parseGradleDependenciesStatically handles root + declared
            // subprojects
            coords.addAll(staticParser.parseGradleDependenciesStatically(projectDir));
        } else {
            // No root build file: walk for any subdir build files (returns empty if none found)
            coords.addAll(parseGradleSubdirs(projectDir));
        }

        return coords.stream().distinct().toList();
    }

    /**
     * Resolves declared (direct) coordinates via POM traversal using Maven Resolver's dependency
     * graph, applying nearest-wins conflict resolution across the full transitive graph. Used when
     * only direct coordinates are known (static parsing).
     *
     * <p>Includes {@code compile}, {@code provided}, and {@code test} scoped transitive
     * dependencies so that OpenRewrite can resolve types in both main and test source sets.
     * Excludes {@code runtime} and {@code system} scoped transitives — consistent with Stage 2.
     *
     * <p>Overridable so tests can intercept resolution without network access.
     */
    protected List<Path> resolveWithPomTraversal(List<String> coordinates) {
        logger.info(
                "Resolving " + coordinates.size() + " declared dependencies via Maven Resolver");
        List<Dependency> deps = new ArrayList<>();
        for (String it : coordinates) {
            deps.add(new Dependency(new DefaultArtifact(it), "compile"));
        }
        CollectRequest collectRequest =
                new CollectRequest(deps, List.of(), aetherContext.getRemoteRepos());
        ScopeDependencyFilter scopeFilter =
                new ScopeDependencyFilter(null, List.of("runtime", "system"));
        DependencyRequest depRequest = new DependencyRequest(collectRequest, scopeFilter);
        try {
            List<Path> resolved = new ArrayList<>();
            for (ArtifactResult it :
                    aetherContext
                            .getSystem()
                            .resolveDependencies(aetherContext.getSession(), depRequest)
                            .getArtifactResults()) {
                Artifact artifact = it.getArtifact();
                Path path = artifact != null ? artifact.getPath() : null;
                if (path != null) {
                    resolved.add(path);
                }
            }
            return resolved;
        } catch (DependencyResolutionException e) {
            List<Path> partial = new ArrayList<>();
            DependencyResult result = e.getResult();
            List<ArtifactResult> artifactResults =
                    result != null ? result.getArtifactResults() : null;
            if (artifactResults != null) {
                for (ArtifactResult it : artifactResults) {
                    Artifact artifact = it.getArtifact();
                    Path path = artifact != null ? artifact.getPath() : null;
                    if (path != null) {
                        partial.add(path);
                    }
                }
            }
            String firstError = null;
            String message = e.getMessage();
            if (message != null) {
                for (String line : message.split("\r\n|\n|\r", -1)) {
                    if (!line.isBlank()) {
                        firstError = line;
                        break;
                    }
                }
            }
            if (!partial.isEmpty()) {
                logger.warn(
                        "Partial classpath resolution ("
                                + partial.size()
                                + " JAR(s); some deps missing): "
                                + firstError);
                return partial;
            } else {
                logger.warn("Could not resolve project classpath: " + firstError);
                return List.of();
            }
        }
    }

    /**
     * Finds all {@code pom.xml} files reachable from {@code projectDir} — following declared {@code
     * <modules>} and walking subdirectories up to depth 3 — and returns the union of their declared
     * compile/runtime dependency coordinates.
     */
    private List<String> discoverAndParseMavenPoms(Path projectDir) {
        Set<Path> pomDirs = new LinkedHashSet<>();

        Path rootPom = projectDir.resolve("pom.xml");
        if (Files.exists(rootPom)) {
            pomDirs.add(projectDir);
            collectModuleDirs(projectDir, pomDirs, 0);
        } else {
            // No root aggregator — walk subdirs up to depth 3 for standalone modules
            walkForPomDirs(projectDir, pomDirs);
        }

        List<String> coordinates = new ArrayList<>();
        for (Path dir : pomDirs) {
            coordinates.addAll(staticParser.parseMavenDependencies(dir));
        }
        return coordinates;
    }

    /**
     * Recursively follows {@code <modules>} declarations to collect multi-module POM directories.
     */
    private void collectModuleDirs(Path dir, Set<Path> found, int depth) {
        if (depth >= 3) {
            return;
        }
        try {
            Path aggregatorPom = dir.resolve("pom.xml");
            Model model;
            try (InputStream it = new FileInputStream(aggregatorPom.toFile())) {
                model = new MavenXpp3Reader().read(it);
            }
            for (String module : model.getModules()) {
                Path moduleDir = dir.resolve(module);
                if (!Files.exists(moduleDir.resolve("pom.xml"))) {
                    logger.warn(
                            "Stage 3: missing pom.xml for Maven module '"
                                    + module
                                    + "' declared in "
                                    + aggregatorPom);
                } else if (found.add(moduleDir)) {
                    collectModuleDirs(moduleDir, found, depth + 1);
                }
            }
        } catch (Exception e) {
            logger.warn(
                    "Stage 3: failed to parse Maven modules in "
                            + dir.getFileName()
                            + ": "
                            + e.getMessage());
        }
    }

    /**
     * Walks descriptor files under {@code projectDir}, collecting parent directories of found
     * {@code pom.xml} files. Descriptor files are one level below the build-unit directory, so the
     * file-walk depth is one greater than the supported build-unit subdirectory depth.
     */
    private void walkForPomDirs(Path projectDir, Set<Path> found) {
        try (Stream<Path> stream = Files.walk(projectDir, FALLBACK_DESCRIPTOR_FILE_WALK_DEPTH)) {
            stream.filter(path -> !isInDescriptorDiscoveryExcludedDir(projectDir, path))
                    .filter(path -> {
                        Path fileName = path.getFileName();
                        return fileName != null && fileName.toString().equals("pom.xml");
                    })
                    .forEach(pomFile -> found.add(pomFile.getParent()));
        } catch (Exception e) {
            logger.warn("Stage 3: failed to walk for pom.xml files: " + e.getMessage());
        }
    }

    /**
     * Walks descriptor files under {@code projectDir}, calling {@link
     * StaticBuildFileParser#parseGradleDependenciesStatically} for each subdirectory containing a
     * {@code build.gradle} or {@code build.gradle.kts} file.
     *
     * <p>Used when there is no root build file but build files exist in subdirectories.
     */
    private List<String> parseGradleSubdirs(Path projectDir) {
        List<String> coords = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(projectDir, FALLBACK_DESCRIPTOR_FILE_WALK_DEPTH)) {
            stream.filter(
                            path -> {
                                if (isInDescriptorDiscoveryExcludedDir(projectDir, path)) {
                                    return false;
                                }
                                Path fileName = path.getFileName();
                                if (fileName == null) {
                                    return false;
                                }
                                String name = fileName.toString();
                                return !Objects.equals(path.getParent(), projectDir)
                                        && (name.equals("build.gradle")
                                                || name.equals("build.gradle.kts"));
                            })
                    .forEach(buildFile ->
                            coords.addAll(
                                    staticParser.parseGradleDependenciesStatically(
                                            buildFile.getParent())));
        } catch (Exception e) {
            logger.warn("Stage 3: failed to walk Gradle build files in subdirs: " + e.getMessage());
        }
        return coords;
    }

    private boolean isInDescriptorDiscoveryExcludedDir(Path projectDir, Path path) {
        Path relative = projectDir.relativize(path);
        for (Path segment : relative) {
            Path fileName = segment.getFileName();
            if (descriptorDiscoveryExcludedDirNames.contains(
                    fileName != null ? fileName.toString() : null)) {
                return true;
            }
        }
        return false;
    }
}
