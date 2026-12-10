package io.github.skhokhlov.rewriterunner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.config.RepositoryConfig;
import io.github.skhokhlov.rewriterunner.config.ToolConfigDefaults;

import org.eclipse.aether.ConfigurationProperties;
import org.eclipse.aether.collection.DependencySelector;
import org.eclipse.aether.repository.RemoteRepository;
import org.eclipse.aether.repository.RepositoryPolicy;
import org.eclipse.aether.util.graph.selector.AndDependencySelector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.List;
import java.util.NoSuchElementException;

class AetherContextTest {
    private Path tempDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        tempDir = Files.createTempDirectory("aetherctx-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(tempDir);
    }

    @Test
    @DisplayName("build uses localRepoDir as the session local repository")
    void buildUsesLocalRepoDirAsTheSessionLocalRepository() {
        Path localRepo = tempDir.resolve("my-local-repo");
        AetherContext ctx = AetherContext.build(localRepo, NoOpRunnerLogger.INSTANCE);
        Path sessionLocalRepo =
                ctx.getSession().getLocalRepository().getBasePath().toAbsolutePath();
        assertEquals(localRepo.toAbsolutePath(), sessionLocalRepo);
    }

    @Test
    @DisplayName("build creates localRepoDir if it does not exist")
    void buildCreatesLocalRepoDirIfItDoesNotExist() {
        Path localRepo = tempDir.resolve("does-not-exist-yet");
        AetherContext.build(localRepo, NoOpRunnerLogger.INSTANCE);
        assertTrue(localRepo.toFile().isDirectory(), "localRepoDir should be created");
    }

    @Test
    @DisplayName("build attaches a transfer listener to the session for download progress logging")
    void buildAttachesATransferListenerToTheSessionForDownloadProgressLogging() {
        AetherContext ctx = AetherContext.build(tempDir.resolve("repo"), NoOpRunnerLogger.INSTANCE);
        assertNotNull(
                ctx.getSession().getTransferListener(),
                "Session must have a non-null transfer listener so download progress is logged");
    }

    @Test
    @DisplayName("build configures a DependencyGraphTransformer for conflict resolution")
    void buildConfiguresADependencyGraphTransformerForConflictResolution() {
        AetherContext ctx = AetherContext.build(tempDir.resolve("repo"), NoOpRunnerLogger.INSTANCE);
        assertNotNull(
                ctx.getSession().getDependencyGraphTransformer(),
                "Session must have a DependencyGraphTransformer so Maven conflict "
                        + "resolution selects one version per artifact");
    }

    @Test
    @DisplayName("build with different localRepoDir values produces independent contexts")
    void buildWithDifferentLocalRepoDirValuesProducesIndependentContexts() {
        Path repoA = tempDir.resolve("repo-a");
        Path repoB = tempDir.resolve("repo-b");
        AetherContext ctxA = AetherContext.build(repoA, NoOpRunnerLogger.INSTANCE);
        AetherContext ctxB = AetherContext.build(repoB, NoOpRunnerLogger.INSTANCE);
        Path pathA = ctxA.getSession().getLocalRepository().getBasePath().toAbsolutePath();
        Path pathB = ctxB.getSession().getLocalRepository().getBasePath().toAbsolutePath();
        assertEquals(repoA.toAbsolutePath(), pathA);
        assertEquals(repoB.toAbsolutePath(), pathB);
    }

    // ─── includeMavenCentral ──────────────────────────────────────────────────

    @Test
    @DisplayName("build by default includes Maven Central in remoteRepos")
    void buildByDefaultIncludesMavenCentralInRemoteRepos() {
        AetherContext ctx = AetherContext.build(tempDir.resolve("repo"), NoOpRunnerLogger.INSTANCE);
        assertTrue(
                ctx.getRemoteRepos().stream()
                        .anyMatch(it -> it.getUrl().equals("https://repo.maven.apache.org/maven2")),
                "Maven Central should be present by default");
    }

    // ─── downloadThreads ──────────────────────────────────────────────────────

    @Test
    @DisplayName("build uses default downloadThreads of 5")
    void buildUsesDefaultDownloadThreadsOf5() {
        AetherContext ctx = AetherContext.build(tempDir.resolve("repo"), NoOpRunnerLogger.INSTANCE);
        assertEquals(
                5,
                ctx.getSession().getConfigProperties().get("aether.connector.basic.threads"),
                "Default download threads should be 5");
    }

    @Test
    @DisplayName("build with custom downloadThreads=10 sets the connector threads property")
    void buildWithCustomDownloadThreads10SetsTheConnectorThreadsProperty() {
        AetherContext ctx = buildWithDownloadThreads(tempDir.resolve("repo"), 10);
        assertEquals(
                10,
                ctx.getSession().getConfigProperties().get("aether.connector.basic.threads"),
                "Download threads should be 10");
    }

    @Test
    @DisplayName("build with downloadThreads=1 sets single-threaded downloads")
    void buildWithDownloadThreads1SetsSingleThreadedDownloads() {
        AetherContext ctx = buildWithDownloadThreads(tempDir.resolve("repo"), 1);
        assertEquals(
                1,
                ctx.getSession().getConfigProperties().get("aether.connector.basic.threads"),
                "Download threads should be 1");
    }

    @Test
    @DisplayName("build converts resolver Duration values to millisecond config properties")
    void buildConvertsResolverDurationValuesToMillisecondConfigProperties() {
        AetherContext ctx =
                AetherContext.build(
                        tempDir.resolve("repo"),
                        List.of(),
                        Duration.ofMillis(12_345),
                        Duration.ofSeconds(67),
                        ToolConfigDefaults.ARTIFACT_DOWNLOAD_THREADS,
                        List.of(),
                        ToolConfigDefaults.INCLUDE_MAVEN_CENTRAL,
                        NoOpRunnerLogger.INSTANCE);
        assertEquals(
                12_345,
                ctx.getSession()
                        .getConfigProperties()
                        .get(ConfigurationProperties.CONNECT_TIMEOUT));
        assertEquals(
                67_000,
                ctx.getSession()
                        .getConfigProperties()
                        .get(ConfigurationProperties.REQUEST_TIMEOUT));
    }

    // ─── dependency selector ──────────────────────────────────────────────────

    @Test
    @DisplayName("session without excludeScopesFromGraph uses AndDependencySelector")
    void sessionWithoutExcludeScopesFromGraphUsesAndDependencySelector() {
        AetherContext ctx = AetherContext.build(tempDir.resolve("repo"), NoOpRunnerLogger.INSTANCE);
        DependencySelector selector = ctx.getSession().getDependencySelector();
        assertNotNull(selector, "Session must have a dependency selector");
        assertTrue(
                selector instanceof AndDependencySelector,
                "Selector must be an AndDependencySelector");
    }

    @Test
    @DisplayName(
            "session without excludeScopesFromGraph does not prune test-scoped transitive deps")
    void sessionWithoutExcludeScopesFromGraphDoesNotPruneTestScopedTransitiveDeps() {
        AetherContext ctx = AetherContext.build(tempDir.resolve("repo"), NoOpRunnerLogger.INSTANCE);
        String selectorStr = String.valueOf(ctx.getSession().getDependencySelector());
        assertFalse(
                selectorStr.contains("ScopeDependency"),
                "Default context (project) should not have a ScopeDependencySelector: "
                        + selectorStr);
    }

    @Test
    @DisplayName("session with excludeScopesFromGraph includes ScopeDependencySelector in chain")
    void sessionWithExcludeScopesFromGraphIncludesScopeDependencySelectorInChain() {
        AetherContext ctx =
                AetherContext.build(
                        tempDir.resolve("repo"),
                        List.of(),
                        ToolConfigDefaults.ARTIFACT_RESOLVER_CONNECT_TIMEOUT,
                        ToolConfigDefaults.ARTIFACT_RESOLVER_REQUEST_TIMEOUT,
                        ToolConfigDefaults.ARTIFACT_DOWNLOAD_THREADS,
                        List.of("test", "provided", "system"),
                        ToolConfigDefaults.INCLUDE_MAVEN_CENTRAL,
                        NoOpRunnerLogger.INSTANCE);
        String selectorStr = String.valueOf(ctx.getSession().getDependencySelector());
        assertTrue(
                selectorStr.contains("test") && selectorStr.contains("provided"),
                "Recipe context should have ScopeDependencySelector excluding test/provided: "
                        + selectorStr);
    }

    // ─── repository trust policy ──────────────────────────────────────────────

    @Test
    @DisplayName(
            "Maven Central repository uses UPDATE_POLICY_DAILY to limit redundant remote checks")
    void mavenCentralRepositoryUsesUpdatePolicyDailyToLimitRedundantRemoteChecks() {
        AetherContext ctx = AetherContext.build(tempDir.resolve("repo"), NoOpRunnerLogger.INSTANCE);
        RemoteRepository central =
                first(ctx.getRemoteRepos(), "https://repo.maven.apache.org/maven2");
        assertEquals(
                RepositoryPolicy.UPDATE_POLICY_DAILY,
                central.getPolicy(false).getArtifactUpdatePolicy(),
                "Maven Central should use UPDATE_POLICY_DAILY");
    }

    @Test
    @DisplayName(
            "Maven Central repository uses CHECKSUM_POLICY_IGNORE to trust artifacts without"
                    + " checksums")
    void mavenCentralRepositoryUsesChecksumPolicyIgnoreToTrustArtifactsWithoutChecksums() {
        AetherContext ctx = AetherContext.build(tempDir.resolve("repo"), NoOpRunnerLogger.INSTANCE);
        RemoteRepository central =
                first(ctx.getRemoteRepos(), "https://repo.maven.apache.org/maven2");
        assertEquals(
                RepositoryPolicy.CHECKSUM_POLICY_IGNORE,
                central.getPolicy(false).getChecksumPolicy(),
                "Maven Central should use CHECKSUM_POLICY_IGNORE");
    }

    @Test
    @DisplayName("extra repository also uses UPDATE_POLICY_DAILY and CHECKSUM_POLICY_IGNORE")
    void extraRepositoryAlsoUsesUpdatePolicyDailyAndChecksumPolicyIgnore() {
        AetherContext ctx =
                buildWithRepositories(
                        tempDir.resolve("repo"),
                        List.of(new RepositoryConfig("https://private.example.com/maven2")),
                        ToolConfigDefaults.INCLUDE_MAVEN_CENTRAL);
        RemoteRepository extra = first(ctx.getRemoteRepos(), "https://private.example.com/maven2");
        assertEquals(
                RepositoryPolicy.UPDATE_POLICY_DAILY,
                extra.getPolicy(false).getArtifactUpdatePolicy());
        assertEquals(
                RepositoryPolicy.CHECKSUM_POLICY_IGNORE,
                extra.getPolicy(false).getChecksumPolicy());
    }

    @Test
    @DisplayName("build with includeMavenCentral=false excludes Maven Central from remoteRepos")
    void buildWithIncludeMavenCentralFalseExcludesMavenCentralFromRemoteRepos() {
        RepositoryConfig extraRepo =
                new RepositoryConfig("https://nexus.example.com/repository/maven-public");
        AetherContext ctx =
                buildWithRepositories(tempDir.resolve("repo"), List.of(extraRepo), false);
        assertTrue(
                ctx.getRemoteRepos().stream()
                        .noneMatch(
                                it -> it.getUrl().equals("https://repo.maven.apache.org/maven2")),
                "Maven Central should be absent when includeMavenCentral=false");
        assertTrue(
                ctx.getRemoteRepos().stream()
                        .anyMatch(it ->
                                it.getUrl()
                                        .equals(
                                                "https://nexus.example.com/repository/maven-public")),
                "Extra repo should still be present");
    }

    private static AetherContext buildWithDownloadThreads(Path localRepoDir, int downloadThreads) {
        return AetherContext.build(
                localRepoDir,
                List.of(),
                ToolConfigDefaults.ARTIFACT_RESOLVER_CONNECT_TIMEOUT,
                ToolConfigDefaults.ARTIFACT_RESOLVER_REQUEST_TIMEOUT,
                downloadThreads,
                List.of(),
                ToolConfigDefaults.INCLUDE_MAVEN_CENTRAL,
                NoOpRunnerLogger.INSTANCE);
    }

    private static AetherContext buildWithRepositories(
            Path localRepoDir,
            List<RepositoryConfig> extraRepositories,
            boolean includeMavenCentral) {
        return AetherContext.build(
                localRepoDir,
                extraRepositories,
                ToolConfigDefaults.ARTIFACT_RESOLVER_CONNECT_TIMEOUT,
                ToolConfigDefaults.ARTIFACT_RESOLVER_REQUEST_TIMEOUT,
                ToolConfigDefaults.ARTIFACT_DOWNLOAD_THREADS,
                List.of(),
                includeMavenCentral,
                NoOpRunnerLogger.INSTANCE);
    }

    private static RemoteRepository first(List<RemoteRepository> repos, String url) {
        return repos.stream()
                .filter(it -> it.getUrl().equals(url))
                .findFirst()
                .orElseThrow(() ->
                        new NoSuchElementException(
                                "Collection contains no element matching the predicate."));
    }

    private static boolean deleteRecursively(Path root) {
        if (!Files.exists(root)) {
            return true;
        }
        boolean[] ok = {true};
        try {
            Files.walkFileTree(
                    root,
                    new SimpleFileVisitor<>() {
                        @Override
                        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                            try {
                                Files.delete(file);
                            } catch (IOException e) {
                                ok[0] = false;
                            }
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFileFailed(Path file, IOException exc) {
                            ok[0] = false;
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult postVisitDirectory(Path dir, IOException exc) {
                            try {
                                Files.delete(dir);
                            } catch (IOException e) {
                                ok[0] = false;
                            }
                            return FileVisitResult.CONTINUE;
                        }
                    });
        } catch (IOException e) {
            return false;
        }
        return ok[0];
    }
}
