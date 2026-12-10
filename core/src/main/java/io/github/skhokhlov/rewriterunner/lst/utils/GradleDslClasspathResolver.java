package io.github.skhokhlov.rewriterunner.lst.utils;

import io.github.skhokhlov.rewriterunner.RunnerLogger;
import io.github.skhokhlov.rewriterunner.Unchecked;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Resolves the Gradle DSL classpath used when parsing Gradle build scripts.
 *
 * <p>Gradle Groovy DSL files ({@code .gradle}) and Gradle Kotlin DSL files ({@code *.gradle.kts})
 * need the Gradle API on the classpath for type resolution. Plain {@code .kt} sources and
 * non-Gradle {@code .kts} scripts do <b>not</b> receive this classpath.
 *
 * <p>Lookup order:
 *
 * <ol>
 *   <li>{@code GRADLE_HOME} environment variable — use {@code $GRADLE_HOME/lib/}.
 *   <li>Gradle wrapper properties ({@code gradle/wrapper/gradle-wrapper.properties}) in the project
 *       directory — parse the declared Gradle version and locate the unpacked distribution under
 *       {@code ~/.gradle/wrapper/dists/}.
 *   <li>Any available distribution under {@code ~/.gradle/wrapper/dists/} — picks the most recently
 *       modified one as a best-effort fallback.
 * </ol>
 *
 * <p>Only JARs directly inside {@code lib/} are included (not {@code lib/plugins/} or {@code
 * lib/agents/}).
 *
 * <p>Internal API: not part of the supported library surface.
 */
public final class GradleDslClasspathResolver {
    private final RunnerLogger logger;
    private final VersionDetector versionDetector;

    public GradleDslClasspathResolver(RunnerLogger logger, VersionDetector versionDetector) {
        this.logger = logger;
        this.versionDetector = versionDetector;
    }

    /**
     * Returns the list of Gradle API JARs for build-script parsing, or an empty list when no Gradle
     * installation can be located.
     *
     * <p>Internal API: not part of the supported library surface.
     */
    public List<Path> resolveGradleDslClasspath(Path projectDir) {
        @Nullable Path gradleHome;
        try {
            gradleHome = findGradleHome(projectDir);
        } catch (IOException e) {
            throw Unchecked.rethrow(e);
        }
        if (gradleHome == null) {
            logger.warn(
                    "Gradle DSL classpath not added: no Gradle installation found "
                            + "(set GRADLE_HOME or add a Gradle wrapper to the project)");
            return List.of();
        }
        Path libDir = gradleHome.resolve("lib");
        if (!Files.isDirectory(libDir)) {
            logger.warn("Gradle lib/ directory not found at " + libDir);
            return List.of();
        }
        try (Stream<Path> stream = Files.list(libDir)) {
            return stream.filter(it -> it.getFileName().toString().endsWith(".jar"))
                    .filter(it -> Files.isRegularFile(it))
                    .toList();
        } catch (IOException e) {
            throw Unchecked.rethrow(e);
        }
    }

    /**
     * Resolves the root directory of a Gradle installation, trying (in order):
     *
     * <ol>
     *   <li>{@code GRADLE_HOME} env var.
     *   <li>Gradle version declared in the project's wrapper properties.
     *   <li>Any distribution cached under {@code ~/.gradle/wrapper/dists/} (most recently
     *       modified).
     * </ol>
     */
    private @Nullable Path findGradleHome(Path projectDir) throws IOException {
        String gradleHomeEnv = System.getenv("GRADLE_HOME");
        if (gradleHomeEnv != null && !gradleHomeEnv.isBlank()) {
            Path path = Path.of(gradleHomeEnv);
            if (Files.isDirectory(path)) {
                logger.info("Using Gradle installation from GRADLE_HOME: " + path);
                return path;
            }
        }

        Path gradleUserHome = Path.of(System.getProperty("user.home")).resolve(".gradle");
        Path distsRoot = gradleUserHome.resolve("wrapper/dists");

        Path wrapperProps = projectDir.resolve("gradle/wrapper/gradle-wrapper.properties");
        if (Files.isRegularFile(wrapperProps)) {
            String gradleVersion = versionDetector.parseGradleVersionFromWrapper(wrapperProps);
            if (gradleVersion != null && Files.isDirectory(distsRoot)) {
                Path match = findGradleDistribution(distsRoot, gradleVersion);
                if (match != null) {
                    logger.info(
                            "Using Gradle "
                                    + gradleVersion
                                    + " distribution from wrapper cache: "
                                    + match);
                    return match;
                }
            }
        }

        if (Files.isDirectory(distsRoot)) {
            Path newest = newestByLastModified(scanGradleDistributions(distsRoot));
            if (newest != null) {
                logger.info("Using Gradle distribution (best-effort fallback): " + newest);
                return newest;
            }
        }

        return null;
    }

    /**
     * Kotlin's {@code maxByOrNull { Files.getLastModifiedTime(it).toMillis() }}: the first element
     * with the greatest value wins, and a single element is returned without reading its time.
     */
    private static @Nullable Path newestByLastModified(List<Path> candidates) throws IOException {
        Iterator<Path> iterator = candidates.iterator();
        if (!iterator.hasNext()) {
            return null;
        }
        Path maxElem = iterator.next();
        if (!iterator.hasNext()) {
            return maxElem;
        }
        long maxValue = Files.getLastModifiedTime(maxElem).toMillis();
        do {
            Path e = iterator.next();
            long v = Files.getLastModifiedTime(e).toMillis();
            if (maxValue < v) {
                maxElem = e;
                maxValue = v;
            }
        } while (iterator.hasNext());
        return maxElem;
    }

    /**
     * Scans {@code distsRoot} for an unpacked Gradle distribution matching {@code version}.
     *
     * <p>The Gradle wrapper unpacks distributions into a three-level hierarchy: {@code
     * <distsRoot>/gradle-<version>-<type>/<hash>/gradle-<version>/} where the innermost directory
     * is the actual Gradle home (it contains {@code lib/}).
     */
    private @Nullable Path findGradleDistribution(Path distsRoot, String version)
            throws IOException {
        if (!Files.isDirectory(distsRoot)) {
            return null;
        }
        for (Path it : scanGradleDistributions(distsRoot)) {
            if (it.getFileName().toString().startsWith("gradle-" + version)) {
                return it;
            }
        }
        return null;
    }

    /**
     * Traverses the three-level Gradle distribution hierarchy under {@code distsRoot} and returns
     * all leaf directories that contain a {@code lib/} subdirectory.
     *
     * <p>Hierarchy: {@code <distsRoot>/<distDir>/<hashDir>/<gradleHomeDir>/} where the innermost
     * directory is the actual Gradle home (it contains {@code lib/}).
     */
    private List<Path> scanGradleDistributions(Path distsRoot) throws IOException {
        // NOTE(java-port): the two nested Kotlin lambdas are the helpers listHashDirs and
        // listGradleHomes; their IOExceptions escape the stream unchanged through
        // Unchecked.rethrow, as Kotlin let them propagate.
        try (Stream<Path> stream = Files.list(distsRoot)) {
            return stream.filter(it -> Files.isDirectory(it))
                    .flatMap(distDir -> listHashDirs(distDir))
                    .toList();
        }
    }

    private static Stream<Path> listHashDirs(Path distDir) {
        try (Stream<Path> hashStream = Files.list(distDir)) {
            return hashStream
                    .filter(it -> Files.isDirectory(it))
                    .flatMap(hashDir -> listGradleHomes(hashDir))
                    .toList()
                    .stream();
        } catch (IOException e) {
            throw Unchecked.rethrow(e);
        }
    }

    private static Stream<Path> listGradleHomes(Path hashDir) {
        try (Stream<Path> subStream = Files.list(hashDir)) {
            return subStream.filter(it -> Files.isDirectory(it.resolve("lib"))).toList().stream();
        } catch (IOException e) {
            throw Unchecked.rethrow(e);
        }
    }
}
