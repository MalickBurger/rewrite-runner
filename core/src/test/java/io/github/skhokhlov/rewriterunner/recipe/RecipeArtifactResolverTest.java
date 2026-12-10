package io.github.skhokhlov.rewriterunner.recipe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.AetherContext;
import io.github.skhokhlov.rewriterunner.MavenTransferListener;
import io.github.skhokhlov.rewriterunner.NoOpRunnerLogger;
import io.github.skhokhlov.rewriterunner.RunnerLogger;
import io.github.skhokhlov.rewriterunner.config.RepositoryConfig;
import io.github.skhokhlov.rewriterunner.config.ToolConfigDefaults;

import org.eclipse.aether.ConfigurationProperties;
import org.eclipse.aether.RepositorySystem;
import org.eclipse.aether.RepositorySystemSession;
import org.eclipse.aether.repository.LocalRepository;
import org.eclipse.aether.repository.RemoteRepository;
import org.eclipse.aether.supplier.RepositorySystemSupplier;
import org.eclipse.aether.util.graph.transformer.ClassicConflictResolver;
import org.eclipse.aether.util.graph.transformer.JavaScopeDeriver;
import org.eclipse.aether.util.graph.transformer.JavaScopeSelector;
import org.eclipse.aether.util.graph.transformer.NearestVersionSelector;
import org.eclipse.aether.util.graph.transformer.SimpleOptionalitySelector;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.jar.JarOutputStream;
import java.util.stream.Collectors;
import java.util.stream.Stream;

// NOTE(java-port): the Kotlin file carried @file:Suppress("DEPRECATION").
@SuppressWarnings("deprecation")
class RecipeArtifactResolverTest {
    /** Simple {@link RunnerLogger} that records calls for assertion in tests. */
    private static final class CapturingLogger implements RunnerLogger {
        record LogEntry(String level, String message) {
            // NOTE(java-port): Kotlin data-class toString, as interpolated into failure messages.
            @Override
            public String toString() {
                return "LogEntry(level=" + level + ", message=" + message + ")";
            }
        }

        final List<LogEntry> entries = new ArrayList<>();

        @Override
        public void lifecycle(String message) {
            entries.add(new LogEntry("INFO", message));
        }

        @Override
        public void info(String message) {
            entries.add(new LogEntry("INFO", message));
        }

        @Override
        public void debug(String message) {
            entries.add(new LogEntry("DEBUG", message));
        }

        @Override
        public void warn(String message) {
            entries.add(new LogEntry("WARN", message));
        }

        @Override
        public void error(String message, @Nullable Throwable cause) {
            entries.add(new LogEntry("ERROR", message));
        }

        List<String> warnings() {
            return entries.stream()
                    .filter(it -> it.level().equals("WARN"))
                    .map(LogEntry::message)
                    .toList();
        }
    }

    private Path cacheDir = Path.of("");

    @BeforeEach
    void createCacheDir() throws Exception {
        cacheDir = Files.createTempDirectory("rart-");
    }

    @AfterEach
    void deleteCacheDir() {
        deleteRecursively(cacheDir);
    }

    private static boolean deleteRecursively(Path root) {
        if (!Files.exists(root)) {
            return true;
        }
        boolean ok = true;
        try (Stream<Path> walk = Files.walk(root)) {
            List<Path> paths = new ArrayList<>(walk.sorted(Comparator.reverseOrder()).toList());
            for (Path p : paths) {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException e) {
                    ok = false;
                }
            }
        } catch (IOException | RuntimeException e) {
            ok = false;
        }
        return ok;
    }

    /** Kotlin {@code runCatching { resolver.resolve(coordinate) }.exceptionOrNull()}. */
    private static @Nullable Throwable resolveFailure(
            RecipeArtifactResolver resolver, String coordinate) {
        try {
            resolver.resolve(coordinate);
            return null;
        } catch (Throwable t) {
            return t;
        }
    }

    /**
     * {@code AetherContext.build(localRepoDir, extraRepositories = ..., includeMavenCentral = ...,
     * logger = ...)} with the Kotlin defaults for every other argument.
     */
    private static AetherContext buildContext(
            Path localRepoDir,
            List<RepositoryConfig> extraRepositories,
            boolean includeMavenCentral,
            RunnerLogger logger) {
        return AetherContext.build(
                localRepoDir,
                extraRepositories,
                ToolConfigDefaults.ARTIFACT_RESOLVER_CONNECT_TIMEOUT,
                ToolConfigDefaults.ARTIFACT_RESOLVER_REQUEST_TIMEOUT,
                ToolConfigDefaults.ARTIFACT_DOWNLOAD_THREADS,
                List.of(),
                includeMavenCentral,
                logger);
    }

    private static void writeEmptyJar(Path path) throws IOException {
        new JarOutputStream(Files.newOutputStream(path)).close();
    }

    /** Accept one connection but never respond, simulating a hung server. */
    private static void startBlackHole(ServerSocket blackHole, long sleepMillis) {
        Thread thread =
                new Thread(() -> {
                    try {
                        Socket conn = blackHole.accept();
                        Thread.sleep(sleepMillis);
                        conn.close();
                    } catch (Exception ignored) {
                        // Kotlin: catch (_: Exception) {}
                    }
                });
        thread.setDaemon(true);
        thread.start();
    }

    // ─── Construction ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("constructor succeeds with minimal arguments")
    void constructorSucceedsWithMinimalArguments() {
        RecipeArtifactResolver resolver =
                new RecipeArtifactResolver(
                        AetherContext.build(
                                cacheDir.resolve("repository"), NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE);
        assertNotNull(resolver);
    }

    @Test
    @DisplayName("constructor succeeds with extra repositories (no credentials)")
    void constructorSucceedsWithExtraRepositoriesNoCredentials() {
        List<RepositoryConfig> repos =
                List.of(new RepositoryConfig("https://repo.example.com/maven2", null, null));
        RecipeArtifactResolver resolver =
                new RecipeArtifactResolver(
                        buildContext(
                                cacheDir.resolve("repository"),
                                repos,
                                ToolConfigDefaults.INCLUDE_MAVEN_CENTRAL,
                                NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE);
        assertNotNull(resolver);
    }

    @Test
    @DisplayName("constructor succeeds with extra repositories with credentials")
    void constructorSucceedsWithExtraRepositoriesWithCredentials() {
        List<RepositoryConfig> repos =
                List.of(
                        new RepositoryConfig(
                                "https://private.example.com/maven2", "user", "secret"));
        RecipeArtifactResolver resolver =
                new RecipeArtifactResolver(
                        buildContext(
                                cacheDir.resolve("repository"),
                                repos,
                                ToolConfigDefaults.INCLUDE_MAVEN_CENTRAL,
                                NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE);
        assertNotNull(resolver);
    }

    // ─── Coordinate validation ────────────────────────────────────────────────

    @Test
    @DisplayName("resolve returns empty list and warns for single-segment coordinate")
    void resolveReturnsEmptyListAndWarnsForSingleSegmentCoordinate() {
        CapturingLogger logger = new CapturingLogger();
        RecipeArtifactResolver resolver =
                new RecipeArtifactResolver(
                        AetherContext.build(
                                cacheDir.resolve("repository"), NoOpRunnerLogger.INSTANCE),
                        logger);
        assertTrue(resolver.resolve("groupIdOnly").isEmpty());
        assertTrue(
                logger.entries.stream()
                        .anyMatch(it ->
                                it.level().equals("WARN") && it.message().contains("groupIdOnly")),
                "Skipped coordinate should be logged at WARN; got: " + logger.entries);
    }

    @Test
    @DisplayName("resolve returns empty list and warns for empty coordinate")
    void resolveReturnsEmptyListAndWarnsForEmptyCoordinate() {
        CapturingLogger logger = new CapturingLogger();
        RecipeArtifactResolver resolver =
                new RecipeArtifactResolver(
                        AetherContext.build(
                                cacheDir.resolve("repository"), NoOpRunnerLogger.INSTANCE),
                        logger);
        assertTrue(resolver.resolve("").isEmpty());
        assertTrue(
                logger.entries.stream().anyMatch(it -> it.level().equals("WARN")),
                "Skipped coordinate should be logged at WARN; got: " + logger.entries);
    }

    @Test
    @DisplayName("resolve returns empty list and warns for coordinate with illegal URI character")
    void resolveReturnsEmptyListAndWarnsForCoordinateWithIllegalUriCharacter() {
        CapturingLogger logger = new CapturingLogger();
        RecipeArtifactResolver resolver =
                new RecipeArtifactResolver(
                        AetherContext.build(
                                cacheDir.resolve("repository"), NoOpRunnerLogger.INSTANCE),
                        logger);
        assertTrue(resolver.resolve("com.example:bad name:1.0").isEmpty());
        List<String> warnings = logger.warnings();
        assertTrue(
                warnings.stream().anyMatch(it -> it.contains("com.example:bad name:1.0")),
                "Skipped coordinate should be named in the WARN line; got: " + warnings);
    }

    @Test
    @DisplayName("resolveAll skips malformed coordinates and resolves valid ones")
    void resolveAllSkipsMalformedCoordinatesAndResolvesValidOnes() throws Exception {
        String group = "recipe.skip";
        String artifactId = "valid-recipe";
        String version = "1.0.0";
        Path fakeRemote = cacheDir.resolve("fake-remote");
        Path artifactDir =
                fakeRemote.resolve(group.replace('.', '/')).resolve(artifactId).resolve(version);
        Files.createDirectories(artifactDir);
        Files.writeString(
                artifactDir.resolve(artifactId + "-" + version + ".pom"),
                "<?xml version=\"1.0\"?>\n"
                        + "<project>\n"
                        + "  <modelVersion>4.0.0</modelVersion>\n"
                        + "  <groupId>"
                        + group
                        + "</groupId>\n"
                        + "  <artifactId>"
                        + artifactId
                        + "</artifactId>\n"
                        + "  <version>"
                        + version
                        + "</version>\n"
                        + "</project>");
        writeEmptyJar(artifactDir.resolve(artifactId + "-" + version + ".jar"));

        RepositorySystem system = new RepositorySystemSupplier().get();
        Path localCache = cacheDir.resolve("local-cache");
        Files.createDirectories(localCache);
        RepositorySystemSession session =
                system.createSessionBuilder()
                        .withLocalRepositories(new LocalRepository(localCache))
                        .setSystemProperties(System.getProperties())
                        .setConfigProperty(ConfigurationProperties.CONNECT_TIMEOUT, 5_000)
                        .setConfigProperty(ConfigurationProperties.REQUEST_TIMEOUT, 5_000)
                        .setConfigProperty(
                                "aether.remoteRepositoryFilter.prefixes.resolvePrefixFiles", false)
                        .setIgnoreArtifactDescriptorRepositories(true)
                        .build();
        List<RemoteRepository> fakeRemoteRepo =
                List.of(
                        new RemoteRepository.Builder(
                                        "fake-central", "default", fakeRemote.toUri().toString())
                                .build());
        CapturingLogger logger = new CapturingLogger();
        RecipeArtifactResolver resolver =
                new RecipeArtifactResolver(
                        new AetherContext(system, session, fakeRemoteRepo), logger);

        List<Path> paths =
                resolver.resolveAll(
                        List.of(
                                group + ":" + artifactId + ":" + version,
                                "com.example:bad name:1.0",
                                "notacoord"));

        assertTrue(
                paths.stream()
                        .anyMatch(it ->
                                it.getFileName()
                                        .toString()
                                        .equals(artifactId + "-" + version + ".jar")),
                "Valid recipe artifact should still resolve; got: " + paths);
        List<String> warnings = logger.warnings();
        assertTrue(
                warnings.stream().anyMatch(it -> it.contains("com.example:bad name:1.0")),
                "Skipped malformed coordinate should be logged; warnings: " + warnings);
        assertTrue(
                warnings.stream().anyMatch(it -> it.contains("notacoord")),
                "Skipped single-segment coordinate should be logged; warnings: " + warnings);
    }

    @Test
    @DisplayName("resolveAll returns empty when every coordinate is malformed")
    void resolveAllReturnsEmptyWhenEveryCoordinateIsMalformed() {
        CapturingLogger logger = new CapturingLogger();
        RecipeArtifactResolver resolver =
                new RecipeArtifactResolver(
                        buildContext(
                                cacheDir.resolve("repository"),
                                List.of(),
                                false,
                                NoOpRunnerLogger.INSTANCE),
                        logger);

        List<Path> paths = resolver.resolveAll(List.of("com.example:bad name:1.0", "notacoord"));

        assertTrue(paths.isEmpty());
        List<String> warnings = logger.warnings();
        assertTrue(
                warnings.stream().anyMatch(it -> it.contains("com.example:bad name:1.0")),
                "Skipped malformed coordinate should be logged; warnings: " + warnings);
        assertTrue(
                warnings.stream().anyMatch(it -> it.contains("notacoord")),
                "Skipped single-segment coordinate should be logged; warnings: " + warnings);
    }

    @Test
    @DisplayName("resolveAll skips malformed coords without triggering LATEST resolution for them")
    void resolveAllSkipsMalformedCoordsWithoutTriggeringLatestResolutionForThem() {
        // Regression guard: a malformed coord must be filtered out *before* any Aether
        // call, including the version-range lookup `resolveCoordinate` performs for
        // a "LATEST" version. Otherwise a bad coord paired with a versionless one would
        // hit `resolveVersionRange` and surface an unrelated IllegalStateException.
        //
        // We assert the skip path directly: with the malformed coord on its own and no
        // Maven Central, `resolveAll` returns empty and warns. If `resolveCoordinate`
        // were invoked on the bad coord, it would throw IAE from `DefaultArtifact`.
        CapturingLogger logger = new CapturingLogger();
        RecipeArtifactResolver resolver =
                new RecipeArtifactResolver(
                        buildContext(
                                cacheDir.resolve("repository"),
                                List.of(),
                                false,
                                NoOpRunnerLogger.INSTANCE),
                        logger);

        List<Path> paths = resolver.resolveAll(List.of("com.example:bad name:1.0"));

        assertTrue(paths.isEmpty());
        List<String> warnings = logger.warnings();
        assertTrue(
                warnings.stream().anyMatch(it -> it.contains("com.example:bad name:1.0")),
                "Skipped malformed coordinate should be logged; warnings: " + warnings);
    }

    @Test
    @DisplayName("resolveAll returns empty list for empty input (regression)")
    void resolveAllReturnsEmptyListForEmptyInputRegression() {
        RecipeArtifactResolver resolver =
                new RecipeArtifactResolver(
                        AetherContext.build(
                                cacheDir.resolve("repository"), NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE);
        assertTrue(resolver.resolveAll(List.of()).isEmpty());
    }

    // ─── Session initialization ───────────────────────────────────────────────

    @Test
    @DisplayName(
            "session initialization does not throw IllegalStateException about missing local"
                    + " repository")
    void sessionInitializationDoesNotThrowIllegalStateExceptionAboutMissingLocalRepository() {
        // Regression test: Maven Resolver 2.x SessionBuilder requires withLocalRepositories()
        // rather than a bootstrap-then-createLocalRepositoryManager approach.
        // The bug manifested as: "No local repository manager or local repositories set on session"
        RecipeArtifactResolver resolver =
                new RecipeArtifactResolver(
                        AetherContext.build(
                                cacheDir.resolve("repository"), NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE);
        Throwable ex =
                resolveFailure(
                        resolver,
                        "io.github.skhokhlov.rewriterunner:nonexistent-artifact-xyz:99.99.99");

        if (ex instanceof IllegalStateException) {
            assertFalse(
                    ex.getMessage() != null
                            && ex.getMessage().toLowerCase(Locale.ROOT).contains("local repositor"),
                    "Session init must not fail with: " + ex.getMessage());
        }
    }

    @Test
    @DisplayName(
            "resolve succeeds for locally cached artifact whose POM has JDK-version profile"
                    + " activations")
    void resolveSucceedsForLocallyCachedArtifactWhosePomHasJdkVersionProfileActivations()
            throws Exception {
        // Regression test: without System.getProperties() on the session, Maven Resolver
        // model builder cannot evaluate profiles like <jdk>[9,)</jdk> and throws:
        // "Failed to determine Java version for profile jdk9plus"
        //
        // This test pre-populates the local Maven cache (cacheDir/repository) with a
        // minimal POM that contains a <jdk> profile — no network access required.
        String groupId = "test.example";
        String artifactId = "profile-jdk-test";
        String version = "1.0.0";

        String pomContent =
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>%GROUP%</groupId>
                  <artifactId>%ARTIFACT%</artifactId>
                  <version>%VERSION%</version>
                  <packaging>jar</packaging>
                  <profiles>
                    <profile>
                      <id>jdk9plus</id>
                      <activation><jdk>[9,)</jdk></activation>
                    </profile>
                    <profile>
                      <id>jdk17plus</id>
                      <activation><jdk>[17,)</jdk></activation>
                    </profile>
                  </profiles>
                </project>\
                """
                        .replace("%GROUP%", groupId)
                        .replace("%ARTIFACT%", artifactId)
                        .replace("%VERSION%", version);

        // Pre-populate the local Maven repository inside cacheDir
        Path artifactDir =
                cacheDir.resolve("repository")
                        .resolve(groupId.replace('.', '/'))
                        .resolve(artifactId)
                        .resolve(version);
        Files.createDirectories(artifactDir);

        String pomName = artifactId + "-" + version + ".pom";
        String jarName = artifactId + "-" + version + ".jar";
        Files.writeString(artifactDir.resolve(pomName), pomContent);
        writeEmptyJar(artifactDir.resolve(jarName));
        // _remote.repositories marks these files as originating from "central" so that
        // EnhancedLocalRepositoryManager doesn't attempt to re-download them.
        Files.writeString(
                artifactDir.resolve("_remote.repositories"),
                pomName + ">central=\n" + jarName + ">central=\n");

        RecipeArtifactResolver resolver =
                new RecipeArtifactResolver(
                        AetherContext.build(
                                cacheDir.resolve("repository"), NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE);
        Throwable ex = resolveFailure(resolver, groupId + ":" + artifactId + ":" + version);

        if (ex != null) {
            // Walk the full exception chain (including suppressed) to detect the bug
            String fullMessage = collectMessages(ex);
            assertFalse(
                    fullMessage
                            .toLowerCase(Locale.ROOT)
                            .contains("Failed to determine Java version".toLowerCase(Locale.ROOT)),
                    "Resolution must not fail with profile evaluation error.\nFull chain:\n"
                            + fullMessage);
        }
    }

    private static String collectMessages(Throwable t) {
        StringBuilder sb = new StringBuilder();
        sb.append(t.getClass().getSimpleName()).append(": ").append(t.getMessage()).append('\n');
        for (Throwable suppressed : t.getSuppressed()) {
            sb.append(collectMessages(suppressed)).append('\n');
        }
        Throwable cause = t.getCause();
        if (cause != null) {
            sb.append(collectMessages(cause)).append('\n');
        }
        return sb.toString();
    }

    // ─── Cache directory setup ────────────────────────────────────────────────

    @Test
    @DisplayName("resolve creates repository subdirectory inside cacheDir")
    void resolveCreatesRepositorySubdirectoryInsideCacheDir() {
        RecipeArtifactResolver resolver =
                new RecipeArtifactResolver(
                        AetherContext.build(
                                cacheDir.resolve("repository"), NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE);
        // Trigger lazy initialization by calling resolve (it will fail on network but
        // the local repository directory is created before the network call)
        resolveFailure(
                resolver, "io.github.skhokhlov.rewriterunner:nonexistent-artifact-xyz:99.99.99");
        // The session setup creates cacheDir/repository
        java.io.File repoDir = cacheDir.resolve("repository").toFile();
        assertTrue(
                repoDir.exists(),
                "Cache repository directory should be created during session init");
    }

    // ─── Timeout behaviour ────────────────────────────────────────────────────

    @Test
    @DisplayName(
            "resolve completes within resolver request timeout when remote server accepts but"
                    + " never responds")
    void resolveCompletesWithinResolverRequestTimeoutWhenRemoteServerAcceptsButNeverResponds()
            throws Exception {
        // Regression test: without an explicit REQUEST_TIMEOUT the Maven Resolver
        // default is 30 minutes, causing the process to hang indefinitely when a
        // remote repository accepts TCP connections but never sends an HTTP response.
        ServerSocket blackHole = new ServerSocket(0); // bind on any free port
        int port = blackHole.getLocalPort();
        // Accept the connection but never respond, simulating a hung server
        startBlackHole(blackHole, 60_000);

        // Pass a custom AetherContext routing ONLY to the black-hole server so network
        // access to Maven Central cannot mask a missing timeout configuration.
        RepositorySystem system = new RepositorySystemSupplier().get();
        Path repoDir = cacheDir.resolve("repository");
        repoDir.toFile().mkdirs();
        RepositorySystemSession session =
                system.createSessionBuilder()
                        .withLocalRepositories(new LocalRepository(repoDir))
                        .setSystemProperties(System.getProperties())
                        .setConfigProperty(ConfigurationProperties.CONNECT_TIMEOUT, 2_000)
                        .setConfigProperty(ConfigurationProperties.REQUEST_TIMEOUT, 2_000)
                        .setConfigProperty(
                                "aether.remoteRepositoryFilter.prefixes.resolvePrefixFiles", false)
                        .setIgnoreArtifactDescriptorRepositories(true)
                        .build();
        List<RemoteRepository> blackHoleRepo =
                List.of(
                        new RemoteRepository.Builder(
                                        "blackhole", "default", "http://127.0.0.1:" + port)
                                .build());
        RecipeArtifactResolver resolver =
                new RecipeArtifactResolver(
                        new AetherContext(system, session, blackHoleRepo),
                        NoOpRunnerLogger.INSTANCE);

        long startMs = System.currentTimeMillis();
        resolveFailure(resolver, "test:missing-artifact:1.0.0");
        long elapsedMs = System.currentTimeMillis() - startMs;

        blackHole.close();
        assertTrue(
                elapsedMs < 10_000,
                "resolve() must honour resolver request timeout and complete in <10 s; took "
                        + elapsedMs
                        + "ms");
    }

    @Test
    @DisplayName(
            "resolve returns partial results instead of throwing when some transitive deps are"
                    + " unavailable")
    void resolveReturnsPartialResultsInsteadOfThrowingWhenSomeTransitiveDepsAreUnavailable()
            throws Exception {
        // Regression test: when DependencyResolutionException is thrown (e.g. because a
        // transitive dependency points to a private repo artifact like a Red Hat patch),
        // resolve() must return whatever JARs were successfully resolved instead of
        // crashing the tool with an "Unhandled exception" message.
        //
        // Setup: root artifact pre-cached locally; its transitive dep is unavailable
        // (the only remote is a black-hole server that never responds).
        String rootGroupId = "test.partial";
        String rootArtifactId = "root-with-missing-dep";
        String rootVersion = "1.0.0";
        String missingArtifactId = "unavailable-transitive";

        String pomContent =
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>%ROOT_GROUP%</groupId>
                  <artifactId>%ROOT_ARTIFACT%</artifactId>
                  <version>%ROOT_VERSION%</version>
                  <packaging>jar</packaging>
                  <dependencies>
                    <dependency>
                      <groupId>%ROOT_GROUP%</groupId>
                      <artifactId>%MISSING_ARTIFACT%</artifactId>
                      <version>1.0.0</version>
                      <scope>runtime</scope>
                    </dependency>
                  </dependencies>
                </project>\
                """
                        .replace("%ROOT_GROUP%", rootGroupId)
                        .replace("%ROOT_ARTIFACT%", rootArtifactId)
                        .replace("%ROOT_VERSION%", rootVersion)
                        .replace("%MISSING_ARTIFACT%", missingArtifactId);

        Path artifactDir =
                cacheDir.resolve(
                        "repository/"
                                + rootGroupId.replace('.', '/')
                                + "/"
                                + rootArtifactId
                                + "/"
                                + rootVersion);
        Files.createDirectories(artifactDir);
        String pomName = rootArtifactId + "-" + rootVersion + ".pom";
        String jarName = rootArtifactId + "-" + rootVersion + ".jar";
        Files.writeString(artifactDir.resolve(pomName), pomContent);
        writeEmptyJar(artifactDir.resolve(jarName));
        // Use "simple" local repo type so Maven Resolver reads cached files directly
        // without verifying their provenance against a remote repository.

        ServerSocket blackHole = new ServerSocket(0);
        int port = blackHole.getLocalPort();
        startBlackHole(blackHole, 30_000);

        // Build a custom AetherContext with a "simple" local repository so the pre-cached
        // root artifact is used as-is, and only the missing transitive dep hits the black-hole.
        RepositorySystem system2 = new RepositorySystemSupplier().get();
        Path repoDir2 = cacheDir.resolve("repository");
        repoDir2.toFile().mkdirs();
        // "simple" type: reads cached files without _remote.repositories checks
        LocalRepository localRepo2 = new LocalRepository(repoDir2, "simple");
        RepositorySystemSession session2 =
                system2.createSessionBuilder()
                        .withLocalRepositories(localRepo2)
                        .setSystemProperties(System.getProperties())
                        .setConfigProperty(ConfigurationProperties.CONNECT_TIMEOUT, 2_000)
                        .setConfigProperty(ConfigurationProperties.REQUEST_TIMEOUT, 2_000)
                        .build();
        List<RemoteRepository> blackHoleRepo2 =
                List.of(
                        new RemoteRepository.Builder(
                                        "blackhole", "default", "http://127.0.0.1:" + port)
                                .build());
        RecipeArtifactResolver resolver =
                new RecipeArtifactResolver(
                        new AetherContext(system2, session2, blackHoleRepo2),
                        NoOpRunnerLogger.INSTANCE);

        // Should NOT throw — partial results (root artifact) are returned
        List<Path> paths = resolver.resolve(rootGroupId + ":" + rootArtifactId + ":" + rootVersion);

        blackHole.close();

        assertTrue(
                !paths.isEmpty(),
                "resolve() must return partial results when some transitive deps are unavailable");
        assertTrue(
                paths.stream().anyMatch(it -> it.getFileName().toString().equals(jarName)),
                "Resolved paths should include root artifact JAR; got: " + paths);
    }

    @Test
    @DisplayName("two-part coordinate with version defaults to LATEST and attempts resolution")
    void twoPartCoordinateWithVersionDefaultsToLatestAndAttemptsResolution() {
        // Coordinate with only groupId:artifactId should default to LATEST.
        // We can't guarantee network access in all environments, so we only verify
        // the code path is entered (i.e. the call starts, may fail gracefully or succeed).
        RecipeArtifactResolver resolver =
                new RecipeArtifactResolver(
                        AetherContext.build(
                                cacheDir.resolve("repository"), NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE);
        Throwable ex =
                resolveFailure(resolver, "com.example.nonexistent:artifact-that-does-not-exist");
        // Either succeeds (unlikely) or throws an exception from the resolver —
        // what we care about is that the version defaulted to LATEST without
        // IllegalArgumentException.
        if (ex != null) {
            assertTrue(
                    !(ex instanceof IllegalArgumentException),
                    "Two-part coordinate should not throw IllegalArgumentException; "
                            + "got: "
                            + ex.getClass().getSimpleName());
        }
    }

    // ─── Download progress logging ─────────────────────────────────────────────

    private static String minimalPom(String groupId, String artifactId, String version) {
        return minimalPom(groupId, artifactId, version, "");
    }

    private static String minimalPom(
            String groupId, String artifactId, String version, String extra) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<project>\n"
                + "  <modelVersion>4.0.0</modelVersion>\n"
                + "  <groupId>"
                + groupId
                + "</groupId>\n"
                + "  <artifactId>"
                + artifactId
                + "</artifactId>\n"
                + "  <version>"
                + version
                + "</version>\n"
                + "  <packaging>jar</packaging>"
                + extra
                + "\n"
                + "</project>";
    }

    /**
     * The {@code publishArtifact} local function of "resolve excludes test-scoped transitive
     * dependencies from the returned JAR list".
     */
    private static void publishScopedArtifact(
            Path fakeRemote, String groupId, String artifactId, String version, String pom)
            throws IOException {
        Path dir = fakeRemote.resolve(groupId.replace('.', '/') + "/" + artifactId + "/" + version);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(artifactId + "-" + version + ".pom"), pom);
        writeEmptyJar(dir.resolve(artifactId + "-" + version + ".jar"));
    }

    @Test
    @DisplayName("resolve excludes test-scoped transitive dependencies from the returned JAR list")
    void resolveExcludesTestScopedTransitiveDependenciesFromTheReturnedJarList() throws Exception {
        // Regression test: without a DependencyFilter, Maven Resolver downloads test-scoped
        // transitive deps (e.g. hazelcast → test deps → vendor-patched artifacts) causing
        // hundreds of spurious WARNs and unnecessary downloads.
        //
        // Setup: a root artifact with one runtime dep and one test dep, both pre-cached.
        // The test dep should NOT appear in the resolved JAR list.
        String rootGroupId = "test.scope";
        String rootArtifactId = "scope-root";
        String rootVersion = "1.0.0";
        String runtimeDepId = "scope-runtime-dep";
        String testDepId = "scope-test-only-dep";

        String rootPom =
                minimalPom(
                        rootGroupId,
                        rootArtifactId,
                        rootVersion,
                        "\n"
                                + "  <dependencies>\n"
                                + "    <dependency>\n"
                                + "      <groupId>"
                                + rootGroupId
                                + "</groupId>\n"
                                + "      <artifactId>"
                                + runtimeDepId
                                + "</artifactId>\n"
                                + "      <version>1.0.0</version>\n"
                                + "      <scope>compile</scope>\n"
                                + "    </dependency>\n"
                                + "    <dependency>\n"
                                + "      <groupId>"
                                + rootGroupId
                                + "</groupId>\n"
                                + "      <artifactId>"
                                + testDepId
                                + "</artifactId>\n"
                                + "      <version>1.0.0</version>\n"
                                + "      <scope>test</scope>\n"
                                + "    </dependency>\n"
                                + "  </dependencies>");

        Path fakeRemote = cacheDir.resolve("fake-remote");

        publishScopedArtifact(fakeRemote, rootGroupId, rootArtifactId, rootVersion, rootPom);
        publishScopedArtifact(
                fakeRemote,
                rootGroupId,
                runtimeDepId,
                "1.0.0",
                minimalPom(rootGroupId, runtimeDepId, "1.0.0"));
        publishScopedArtifact(
                fakeRemote,
                rootGroupId,
                testDepId,
                "1.0.0",
                minimalPom(rootGroupId, testDepId, "1.0.0"));

        RepositorySystem system = new RepositorySystemSupplier().get();
        Path localCache = cacheDir.resolve("local-cache");
        Files.createDirectories(localCache);
        RepositorySystemSession session =
                system.createSessionBuilder()
                        .withLocalRepositories(new LocalRepository(localCache))
                        .setSystemProperties(System.getProperties())
                        .setConfigProperty(ConfigurationProperties.CONNECT_TIMEOUT, 5_000)
                        .setConfigProperty(ConfigurationProperties.REQUEST_TIMEOUT, 5_000)
                        .setConfigProperty(
                                "aether.remoteRepositoryFilter.prefixes.resolvePrefixFiles", false)
                        .setIgnoreArtifactDescriptorRepositories(true)
                        .build();
        List<RemoteRepository> fakeRemoteRepo =
                List.of(
                        new RemoteRepository.Builder(
                                        "fake-central", "default", fakeRemote.toUri().toString())
                                .build());
        RecipeArtifactResolver resolver =
                new RecipeArtifactResolver(
                        new AetherContext(system, session, fakeRemoteRepo),
                        NoOpRunnerLogger.INSTANCE);

        List<Path> paths = resolver.resolve(rootGroupId + ":" + rootArtifactId + ":" + rootVersion);
        List<String> fileNames = paths.stream().map(it -> it.getFileName().toString()).toList();

        assertTrue(
                fileNames.stream().anyMatch(it -> it.contains(runtimeDepId)),
                "Runtime dep JAR should be in resolved paths; got: " + fileNames);
        assertFalse(
                fileNames.stream().anyMatch(it -> it.contains(testDepId)),
                "Test-scoped dep JAR must NOT be in resolved paths; got: " + fileNames);
    }

    @Test
    @DisplayName(
            "resolve emits Downloading/Downloaded log lines when fetching from a remote repository")
    void resolveEmitsDownloadingDownloadedLogLinesWhenFetchingFromARemoteRepository()
            throws Exception {
        // Uses a file:// "remote" so the test is network-free.
        // Maven Resolver's FileTransporter fires full TransferListener events (STARTED,
        // SUCCEEDED) just like the HTTP transporter does, so this exercises the real
        // MavenTransferListener → logger pipeline end-to-end.

        String groupId = "test.download";
        String artifactId = "progress-artifact";
        String version = "1.0.0";

        // Build a minimal POM and empty JAR to serve as the "remote" artifact.
        String pomXml =
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>%GROUP%</groupId>
                  <artifactId>%ARTIFACT%</artifactId>
                  <version>%VERSION%</version>
                  <packaging>jar</packaging>
                </project>\
                """
                        .replace("%GROUP%", groupId)
                        .replace("%ARTIFACT%", artifactId)
                        .replace("%VERSION%", version);
        ByteArrayOutputStream jarBuffer = new ByteArrayOutputStream();
        new JarOutputStream(jarBuffer).close();
        byte[] jarBytes = jarBuffer.toByteArray();

        // Populate the fake remote repository directory.
        Path fakeRemote = cacheDir.resolve("fake-remote");
        Path artifactDir =
                fakeRemote.resolve(groupId.replace('.', '/')).resolve(artifactId).resolve(version);
        Files.createDirectories(artifactDir);
        Files.writeString(artifactDir.resolve(artifactId + "-" + version + ".pom"), pomXml);
        Files.write(artifactDir.resolve(artifactId + "-" + version + ".jar"), jarBytes);

        // Empty local cache — forces a "download" from the fake remote.
        Path localCache = cacheDir.resolve("local-cache");

        // Use a capturing logger to verify MavenTransferListener emits the right messages.
        CapturingLogger capturingLogger = new CapturingLogger();

        // Build AetherContext manually so we can point only at the fake remote.
        RepositorySystem system = new RepositorySystemSupplier().get();
        Files.createDirectories(localCache);
        RepositorySystemSession session =
                system.createSessionBuilder()
                        .withLocalRepositories(new LocalRepository(localCache))
                        .setSystemProperties(System.getProperties())
                        .setTransferListener(new MavenTransferListener(capturingLogger))
                        .setConfigProperty(ConfigurationProperties.CONNECT_TIMEOUT, 5_000)
                        .setConfigProperty(ConfigurationProperties.REQUEST_TIMEOUT, 5_000)
                        .setConfigProperty(
                                "aether.remoteRepositoryFilter.prefixes.resolvePrefixFiles", false)
                        .setIgnoreArtifactDescriptorRepositories(true)
                        .build();
        List<RemoteRepository> fakeRemoteRepo =
                List.of(
                        new RemoteRepository.Builder(
                                        "fake-central", "default", fakeRemote.toUri().toString())
                                .build());
        AetherContext ctx = new AetherContext(system, session, fakeRemoteRepo);

        new RecipeArtifactResolver(ctx, capturingLogger)
                .resolve(groupId + ":" + artifactId + ":" + version);

        List<String> messages =
                capturingLogger.entries.stream().map(CapturingLogger.LogEntry::message).toList();
        assertTrue(
                messages.stream().anyMatch(it -> it.startsWith("Downloading from fake-central:")),
                "Expected 'Downloading from fake-central:' log line; got: " + messages);
        assertTrue(
                messages.stream().anyMatch(it -> it.startsWith("Downloaded from fake-central:")),
                "Expected 'Downloaded from fake-central:' log line; got: " + messages);
    }

    // ─── resolveAll (multi-artifact batch resolution) ─────────────────────────

    /** Kotlin {@code Pair<String, String>} of (artifactId, version). */
    private record Dep(String artifactId, String version) {}

    /**
     * The {@code publishArtifact} local function of "resolveAll applies conflict resolution when
     * multiple recipe artifacts share a common transitive dependency at different versions".
     */
    private static void publishConflictArtifact(
            Path fakeRemote, String group, String artifactId, String version, List<Dep> deps)
            throws IOException {
        String groupPath = group.replace('.', '/');
        Path dir = fakeRemote.resolve(groupPath + "/" + artifactId + "/" + version);
        Files.createDirectories(dir);
        String depsXml =
                deps.stream()
                        .map(d ->
                                "<dependency><groupId>"
                                        + group
                                        + "</groupId>"
                                        + "<artifactId>"
                                        + d.artifactId()
                                        + "</artifactId><version>"
                                        + d.version()
                                        + "</version></dependency>")
                        .collect(Collectors.joining("\n"));
        Files.writeString(
                dir.resolve(artifactId + "-" + version + ".pom"),
                "<?xml version=\"1.0\"?>\n"
                        + "<project>\n"
                        + "  <modelVersion>4.0.0</modelVersion>\n"
                        + "  <groupId>"
                        + group
                        + "</groupId>\n"
                        + "  <artifactId>"
                        + artifactId
                        + "</artifactId>\n"
                        + "  <version>"
                        + version
                        + "</version>\n"
                        + "  "
                        + (!depsXml.isEmpty() ? "<dependencies>" + depsXml + "</dependencies>" : "")
                        + "\n"
                        + "</project>");
        writeEmptyJar(dir.resolve(artifactId + "-" + version + ".jar"));
    }

    @Test
    @DisplayName(
            "resolveAll applies conflict resolution when multiple recipe artifacts share a common"
                    + " transitive dependency at different versions")
    void
            resolveAllAppliesConflictResolutionWhenMultipleRecipeArtifactsShareACommonTransitiveDependencyAtDifferentVersions()
                    throws Exception {
        // When multiple --recipe-artifact flags are passed, resolving each independently
        // causes both versions of a shared transitive dep to appear on the classpath
        // (e.g. jackson:2.14 from recipe-alpha AND jackson:2.15 from recipe-beta).
        // resolveAll() builds a single CollectRequest so Maven's ConflictResolver picks one.
        String group = "recipe.conflict";
        Path fakeRemote = cacheDir.resolve("fake-remote");

        publishConflictArtifact(fakeRemote, group, "shared-lib", "1.0", List.of());
        publishConflictArtifact(fakeRemote, group, "shared-lib", "2.0", List.of());
        publishConflictArtifact(
                fakeRemote, group, "recipe-alpha", "1.0", List.of(new Dep("shared-lib", "1.0")));
        publishConflictArtifact(
                fakeRemote, group, "recipe-beta", "1.0", List.of(new Dep("shared-lib", "2.0")));

        RepositorySystem system = new RepositorySystemSupplier().get();
        Path localCache = cacheDir.resolve("local-cache");
        Files.createDirectories(localCache);
        RepositorySystemSession session =
                system.createSessionBuilder()
                        .withLocalRepositories(new LocalRepository(localCache))
                        .setSystemProperties(System.getProperties())
                        .setDependencyGraphTransformer(
                                new ClassicConflictResolver(
                                        new NearestVersionSelector(),
                                        new JavaScopeSelector(),
                                        new SimpleOptionalitySelector(),
                                        new JavaScopeDeriver()))
                        .setConfigProperty(ConfigurationProperties.CONNECT_TIMEOUT, 5_000)
                        .setConfigProperty(ConfigurationProperties.REQUEST_TIMEOUT, 5_000)
                        .setConfigProperty(
                                "aether.remoteRepositoryFilter.prefixes.resolvePrefixFiles", false)
                        .setIgnoreArtifactDescriptorRepositories(true)
                        .build();
        List<RemoteRepository> fakeRemoteRepo =
                List.of(
                        new RemoteRepository.Builder(
                                        "fake-central", "default", fakeRemote.toUri().toString())
                                .build());
        RecipeArtifactResolver resolver =
                new RecipeArtifactResolver(
                        new AetherContext(system, session, fakeRemoteRepo),
                        NoOpRunnerLogger.INSTANCE);

        List<Path> paths =
                resolver.resolveAll(
                        List.of(group + ":recipe-alpha:1.0", group + ":recipe-beta:1.0"));
        List<Path> sharedLibJars =
                paths.stream()
                        .filter(it -> it.getFileName().toString().startsWith("shared-lib"))
                        .toList();
        assertEquals(
                1,
                sharedLibJars.size(),
                "Conflict resolution should select exactly one version of shared-lib; got: "
                        + sharedLibJars);
    }
}
