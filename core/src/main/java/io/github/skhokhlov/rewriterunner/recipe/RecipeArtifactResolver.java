package io.github.skhokhlov.rewriterunner.recipe;

import io.github.skhokhlov.rewriterunner.AetherContext;
import io.github.skhokhlov.rewriterunner.MavenCoordinates;
import io.github.skhokhlov.rewriterunner.RunnerLogger;
import io.github.skhokhlov.rewriterunner.Unchecked;

import org.eclipse.aether.artifact.Artifact;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.collection.CollectRequest;
import org.eclipse.aether.graph.Dependency;
import org.eclipse.aether.resolution.ArtifactResult;
import org.eclipse.aether.resolution.DependencyRequest;
import org.eclipse.aether.resolution.DependencyResolutionException;
import org.eclipse.aether.resolution.DependencyResult;
import org.eclipse.aether.resolution.VersionRangeRequest;
import org.eclipse.aether.resolution.VersionRangeResolutionException;
import org.eclipse.aether.resolution.VersionRangeResult;
import org.eclipse.aether.util.filter.ScopeDependencyFilter;
import org.eclipse.aether.version.Version;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Resolves Maven coordinates to local JAR file paths using Maven Resolver.
 *
 * <p>Downloads the requested artifact and its transitive runtime dependencies, caching them in the
 * local Maven repository configured on {@code context}. Maven Central and any extra repositories
 * are supplied via {@link AetherContext#build}.
 *
 * <p>Scope handling: recipe artifact resolution typically prunes {@code test}, {@code provided},
 * and {@code system} scopes at the Aether session level (see {@code AetherContext.build}'s {@code
 * excludeScopesFromGraph} parameter). This resolver also applies a {@code ScopeDependencyFilter}
 * (excluding {@code test} and {@code provided}) on dependency requests so only runtime/compile JARs
 * are returned for recipe loading.
 */
public class RecipeArtifactResolver {
    private final AetherContext context;
    private final RunnerLogger logger;
    private final ScopeDependencyFilter runtimeScopeFilter =
            new ScopeDependencyFilter(null, List.of("test", "provided"));

    /**
     * @param context Shared Maven Resolver context (system, session, remote repositories). Use
     *     {@link AetherContext#build} to create one.
     */
    public RecipeArtifactResolver(AetherContext context, RunnerLogger logger) {
        this.context = context;
        this.logger = logger;
    }

    public RunnerLogger getLogger() {
        return logger;
    }

    /**
     * Resolve multiple Maven coordinates together in a single dependency graph, so Maven's conflict
     * resolution (highest version wins) applies across all transitive dependencies. Use this when
     * resolving several recipe artifacts that may share common transitive dependencies at different
     * versions.
     *
     * <p>LATEST version is resolved per-coordinate before the combined resolution.
     *
     * <p>Malformed coordinates (illegal URI characters, fewer than two colon-separated segments)
     * are logged at WARN and skipped — the resolver continues with the remaining well-formed
     * entries rather than aborting the run. Returns an empty list when every coordinate was
     * malformed or the input was empty.
     */
    public final List<Path> resolveAll(List<String> coordinates) {
        if (coordinates.isEmpty()) {
            return List.of();
        }

        // Skip malformed coordinates rather than aborting the run. The filter must
        // happen BEFORE any Aether work — LATEST resolution inside [resolveCoordinate]
        // performs a version-range request that can hit the network, so we exclude bad
        // coordinates from the resolver call entirely.
        List<String> good = new ArrayList<>();
        for (String coord : coordinates) {
            if (isWellFormedCoordinate(coord)) {
                good.add(coord);
            } else {
                warnSkipped(coord);
            }
        }
        if (good.isEmpty()) {
            return List.of();
        }

        List<String> resolvedCoords = new ArrayList<>();
        for (String coord : good) {
            resolvedCoords.add(resolveCoordinate(coord));
        }
        List<Dependency> deps = new ArrayList<>();
        for (String it : resolvedCoords) {
            deps.add(new Dependency(new DefaultArtifact(it), "runtime"));
        }
        CollectRequest collectRequest =
                new CollectRequest(deps, List.of(), context.getRemoteRepos());
        DependencyRequest depRequest = new DependencyRequest(collectRequest, runtimeScopeFilter);

        List<Path> paths;
        try {
            paths =
                    artifactPaths(
                            context.getSystem()
                                    .resolveDependencies(context.getSession(), depRequest)
                                    .getArtifactResults());
        } catch (DependencyResolutionException e) {
            List<Path> partial = partialPaths(e);
            @Nullable String firstError = firstNonBlankLine(e.getMessage());
            if (!partial.isEmpty()) {
                logger.warn(
                        "Partial resolution "
                                + "("
                                + partial.size()
                                + " JAR(s) resolved; some transitive deps missing): "
                                + firstError);
                paths = partial;
            } else {
                logger.error("Cannot resolve recipe artifacts: " + firstError);
                throw Unchecked.rethrow(e);
            }
        }

        logger.info("Resolved " + paths.size() + " JAR(s) total");
        return paths;
    }

    /**
     * Resolve a Maven coordinate (groupId:artifactId:version) to a list of JAR paths (the artifact
     * itself plus its transitive runtime dependencies). Version may be "LATEST" to resolve to the
     * highest available release.
     *
     * <p>When dependency collection encounters errors (e.g. an optional transitive dep points to a
     * private-repo artifact unavailable on Maven Central), the method logs a warning and returns
     * whichever JARs were successfully resolved, rather than throwing.
     *
     * <p>If {@code coordinate} itself is malformed (illegal URI characters, fewer than two
     * colon-separated segments), the method logs at WARN and returns an empty list instead of
     * throwing — a single bad {@code --recipe-artifact} flag must not abort the whole run.
     */
    public final List<Path> resolve(String coordinate) {
        if (!isWellFormedCoordinate(coordinate)) {
            warnSkipped(coordinate);
            return List.of();
        }
        String resolvedCoord = resolveCoordinate(coordinate);

        Dependency dep = new Dependency(new DefaultArtifact(resolvedCoord), "runtime");
        CollectRequest collectRequest = new CollectRequest(dep, context.getRemoteRepos());
        DependencyRequest depRequest = new DependencyRequest(collectRequest, runtimeScopeFilter);

        List<Path> paths;
        try {
            paths =
                    artifactPaths(
                            context.getSystem()
                                    .resolveDependencies(context.getSession(), depRequest)
                                    .getArtifactResults());
        } catch (DependencyResolutionException e) {
            List<Path> partial = partialPaths(e);
            @Nullable String firstError = firstNonBlankLine(e.getMessage());
            if (!partial.isEmpty()) {
                logger.warn(
                        "Partial resolution for "
                                + resolvedCoord
                                + " "
                                + "("
                                + partial.size()
                                + " JAR(s) resolved; some transitive deps missing): "
                                + firstError);
                paths = partial;
            } else {
                logger.error("Cannot resolve " + resolvedCoord + ": " + firstError);
                throw Unchecked.rethrow(e);
            }
        }

        logger.info("      " + resolvedCoord + " → " + paths.size() + " JAR(s)");
        return paths;
    }

    // NOTE(java-port): `artifactResults.mapNotNull { it.artifact?.path }`.
    private static List<Path> artifactPaths(List<ArtifactResult> artifactResults) {
        List<Path> paths = new ArrayList<>();
        for (ArtifactResult it : artifactResults) {
            Artifact artifact = it.getArtifact();
            @Nullable Path path = artifact == null ? null : artifact.getPath();
            if (path != null) {
                paths.add(path);
            }
        }
        return paths;
    }

    // NOTE(java-port): `e.result?.artifactResults?.mapNotNull { it.artifact?.path }.orEmpty()`.
    private static List<Path> partialPaths(DependencyResolutionException e) {
        DependencyResult result = e.getResult();
        if (result == null) {
            return List.of();
        }
        List<ArtifactResult> artifactResults = result.getArtifactResults();
        if (artifactResults == null) {
            return List.of();
        }
        return artifactPaths(artifactResults);
    }

    // NOTE(java-port): `e.message?.lineSequence()?.firstOrNull { it.isNotBlank() }`.
    private static @Nullable String firstNonBlankLine(@Nullable String message) {
        if (message == null) {
            return null;
        }
        for (String line : message.split("\r\n|\n|\r", -1)) {
            if (!line.isBlank()) {
                return line;
            }
        }
        return null;
    }

    /**
     * Versionless coords ({@code groupId:artifactId}) are valid input — {@link #resolveCoordinate}
     * expands them to LATEST. Probe with a synthetic version so we can validate syntax without
     * performing the actual version-range lookup.
     */
    private boolean isWellFormedCoordinate(String raw) {
        String[] parts = raw.split(Pattern.quote(":"), -1);
        if (parts.length < 2) {
            return false;
        }
        String probe = parts.length >= 3 ? raw : raw + ":1";
        return MavenCoordinates.tryParse(probe) != null;
    }

    private void warnSkipped(String coordinate) {
        logger.warn(
                "Skipping malformed recipe artifact coordinate '"
                        + coordinate
                        + "' (needs 'groupId:artifactId[:version]' with no characters illegal in a"
                        + " URI; see DefaultArtifact).");
    }

    private String resolveCoordinate(String coordinate) {
        String[] parts = coordinate.split(Pattern.quote(":"), -1);
        if (parts.length < 2) {
            throw new IllegalArgumentException("Invalid coordinate: " + coordinate);
        }
        String groupId = parts[0];
        String artifactId = parts[1];
        String version = parts.length >= 3 ? parts[2] : "LATEST";
        String resolvedVersion;
        if (version.equalsIgnoreCase("LATEST")) {
            resolvedVersion = resolveLatestVersion(groupId, artifactId);
        } else {
            resolvedVersion = version;
        }
        logger.info("Resolving " + groupId + ":" + artifactId + ":" + resolvedVersion);
        return groupId + ":" + artifactId + ":" + resolvedVersion;
    }

    private String resolveLatestVersion(String groupId, String artifactId) {
        DefaultArtifact artifact = new DefaultArtifact(groupId + ":" + artifactId + ":[0,)");
        VersionRangeRequest request =
                new VersionRangeRequest(artifact, context.getRemoteRepos(), null);
        VersionRangeResult range;
        try {
            range = context.getSystem().resolveVersionRange(context.getSession(), request);
        } catch (VersionRangeResolutionException e) {
            throw Unchecked.rethrow(e);
        }
        Version highest = range.getHighestVersion();
        if (highest == null) {
            throw new IllegalStateException("No versions found for " + groupId + ":" + artifactId);
        }
        return highest.toString();
    }
}
