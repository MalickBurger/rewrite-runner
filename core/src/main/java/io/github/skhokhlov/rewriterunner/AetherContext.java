package io.github.skhokhlov.rewriterunner;

import io.github.skhokhlov.rewriterunner.config.DurationParser;
import io.github.skhokhlov.rewriterunner.config.RepositoryConfig;
import io.github.skhokhlov.rewriterunner.config.ToolConfigDefaults;

import org.eclipse.aether.ConfigurationProperties;
import org.eclipse.aether.RepositorySystem;
import org.eclipse.aether.RepositorySystemSession;
import org.eclipse.aether.repository.LocalRepository;
import org.eclipse.aether.repository.RemoteRepository;
import org.eclipse.aether.repository.RepositoryPolicy;
import org.eclipse.aether.supplier.RepositorySystemSupplier;
import org.eclipse.aether.util.graph.selector.AndDependencySelector;
import org.eclipse.aether.util.graph.selector.ExclusionDependencySelector;
import org.eclipse.aether.util.graph.selector.OptionalDependencySelector;
import org.eclipse.aether.util.graph.selector.ScopeDependencySelector;
import org.eclipse.aether.util.graph.transformer.ClassicConflictResolver;
import org.eclipse.aether.util.graph.transformer.JavaScopeDeriver;
import org.eclipse.aether.util.graph.transformer.JavaScopeSelector;
import org.eclipse.aether.util.graph.transformer.NearestVersionSelector;
import org.eclipse.aether.util.graph.transformer.SimpleOptionalitySelector;
import org.eclipse.aether.util.repository.AuthenticationBuilder;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bundles the three Maven Resolver objects needed by {@link
 * io.github.skhokhlov.rewriterunner.recipe.RecipeArtifactResolver} and {@link
 * io.github.skhokhlov.rewriterunner.lst.DependencyResolutionStage}: a {@link RepositorySystem}, a
 * {@link RepositorySystemSession}, and the list of configured {@link RemoteRepository} instances.
 *
 * <p><b>Two separate instances</b> are created per {@link
 * io.github.skhokhlov.rewriterunner.RewriteRunner#run} invocation, each with a distinct local Maven
 * repository:
 *
 * <ul>
 *   <li><b>Recipe context</b> — local repo at {@code <cacheDir>/repository}, used by {@link
 *       io.github.skhokhlov.rewriterunner.recipe.RecipeArtifactResolver}. Recipe JARs are kept in
 *       the tool's own cache and never written to the user's Maven local repo.
 *   <li><b>Project context</b> — local repo at {@code ~/.m2/repository} (Maven default), used by
 *       {@link io.github.skhokhlov.rewriterunner.lst.DependencyResolutionStage}. Reuses artifacts
 *       already cached by the project's own build without re-downloading them.
 * </ul>
 *
 * <p>Create instances via the {@link #build} factory, passing the desired {@code localRepoDir}
 * explicitly.
 */
public final class AetherContext {
    private final RepositorySystem system;
    private final RepositorySystemSession session;
    private final List<RemoteRepository> remoteRepos;

    /**
     * @param system The Maven Resolver {@link RepositorySystem}.
     * @param session The Maven Resolver session (includes local repository, timeout config, etc.).
     * @param remoteRepos The remote repositories to query during artifact resolution (Maven Central
     *     plus any extras supplied at build time).
     */
    public AetherContext(
            RepositorySystem system,
            RepositorySystemSession session,
            List<RemoteRepository> remoteRepos) {
        this.system = system;
        this.session = session;
        this.remoteRepos = remoteRepos;
    }

    public RepositorySystem getSystem() {
        return system;
    }

    public RepositorySystemSession getSession() {
        return session;
    }

    public List<RemoteRepository> getRemoteRepos() {
        return remoteRepos;
    }

    /** Build a shared {@link AetherContext} with the documented defaults for every option. */
    public static AetherContext build(Path localRepoDir, RunnerLogger logger) {
        return build(
                localRepoDir,
                List.of(),
                ToolConfigDefaults.ARTIFACT_RESOLVER_CONNECT_TIMEOUT,
                ToolConfigDefaults.ARTIFACT_RESOLVER_REQUEST_TIMEOUT,
                ToolConfigDefaults.ARTIFACT_DOWNLOAD_THREADS,
                List.of(),
                ToolConfigDefaults.INCLUDE_MAVEN_CENTRAL,
                logger);
    }

    /**
     * Build a shared {@link AetherContext} from the given configuration.
     *
     * @param localRepoDir Directory used as the local Maven repository. Created if absent. Use a
     *     subdirectory of the tool cache to isolate recipe JARs, or the Maven default ({@code
     *     ~/.m2/repository}) to reuse the user's existing local repository.
     * @param extraRepositories Additional remote Maven repositories beyond Maven Central.
     *     Credentials from {@link RepositoryConfig} are applied when present.
     * @param connectTimeout TCP connection timeout. Defaults to 30 s.
     * @param requestTimeout Socket read / request timeout. Defaults to 60 s. An explicit value
     *     prevents hanging when a remote server accepts the TCP connection but never sends an HTTP
     *     response.
     * @param downloadThreads Number of parallel artifact download threads used by the connector.
     *     Defaults to 5. Increase for faster downloads on high-bandwidth networks; decrease in
     *     resource-constrained environments.
     * @param excludeScopesFromGraph Dependency scopes to prune from the collection graph during POM
     *     traversal. Pruned nodes are never collected, so their POM files are never downloaded. Use
     *     {@code List.of("test", "provided", "system")} for recipe artifact resolution where only
     *     compile/runtime JARs are needed. Leave empty (default) for project dependency resolution
     *     where test-scoped deps are needed for LST type resolution of test sources.
     */
    @SuppressWarnings("deprecation")
    public static AetherContext build(
            Path localRepoDir,
            List<RepositoryConfig> extraRepositories,
            Duration connectTimeout,
            Duration requestTimeout,
            int downloadThreads,
            Collection<String> excludeScopesFromGraph,
            boolean includeMavenCentral,
            RunnerLogger logger) {
        RepositorySystem system = new RepositorySystemSupplier().get();
        localRepoDir.toFile().mkdirs();
        LocalRepository localRepo = new LocalRepository(localRepoDir);
        RepositorySystemSession session =
                system.createSessionBuilder()
                        .withLocalRepositories(localRepo)
                        .setSystemProperties(System.getProperties())
                        .setTransferListener(new MavenTransferListener(logger))
                        // Enable Maven's standard conflict resolution so that when the dependency
                        // graph contains the same artifact at different versions, only one version
                        // is selected (nearest-wins, matching Maven's default behavior). Without
                        // this, Maven Resolver 2.x returns ALL versions, causing duplicate JARs
                        // on the classpath and unnecessary downloads.
                        .setDependencyGraphTransformer(
                                new ClassicConflictResolver(
                                        new NearestVersionSelector(),
                                        new JavaScopeSelector(),
                                        new SimpleOptionalitySelector(),
                                        new JavaScopeDeriver()))
                        // Prune the dependency collection graph to skip downloading POMs for nodes
                        // that will never be used:
                        //  - OptionalDependencySelector: skips optional transitive deps.
                        //  - ExclusionDependencySelector: respects <exclusions> declared in POMs.
                        //  - ScopeDependencySelector (when excludeScopesFromGraph is non-empty):
                        //    prevents collecting nodes whose scope is in the excluded set, so their
                        //    POMs are never fetched. Used for recipe resolution where
                        // test/provided/
                        //    system transitive deps are useless.
                        .setDependencySelector(
                                excludeScopesFromGraph.isEmpty()
                                        ? new AndDependencySelector(
                                                new OptionalDependencySelector(),
                                                new ExclusionDependencySelector())
                                        : new AndDependencySelector(
                                                new ScopeDependencySelector(
                                                        null, excludeScopesFromGraph),
                                                new OptionalDependencySelector(),
                                                new ExclusionDependencySelector()))
                        .setConfigProperty(
                                ConfigurationProperties.CONNECT_TIMEOUT,
                                DurationParser.toMillisInt(
                                        connectTimeout, "resolverConnectTimeout"))
                        .setConfigProperty(
                                ConfigurationProperties.REQUEST_TIMEOUT,
                                DurationParser.toMillisInt(
                                        requestTimeout, "resolverRequestTimeout"))
                        .setConfigProperty("aether.connector.basic.threads", downloadThreads)
                        // Disable downloading remote prefix-filter index files (Maven Resolver
                        // 2.x).
                        // Without this, Maven Resolver downloads large /.index/prefixes.txt files
                        // from
                        // each remote repository before resolving any artifacts, causing
                        // delays/hangs.
                        .setConfigProperty(
                                "aether.remoteRepositoryFilter.prefixes.resolvePrefixFiles", false)
                        // Bypass per-session update rechecks. Once an artifact's update status has
                        // been
                        // checked in the current JVM session, skip re-checking it for subsequent
                        // requests.
                        .setConfigProperty("aether.updateCheckManager.sessionState", "bypass")
                        // Ignore <repositories> sections declared in dependency POMs.
                        // Without this, Maven Resolver contacts every third-party repo declared by
                        // transitive dependencies, causing slow resolution or hangs.
                        .setIgnoreArtifactDescriptorRepositories(true)
                        .build();

        // Trust policy applied to all repositories:
        // - UPDATE_POLICY_DAILY: once an artifact is in the local cache it is refetched from remote
        // daily, eliminating redundant HEAD/GET checks on re-runs.
        // - CHECKSUM_POLICY_IGNORE: do not fail or re-download when a repository omits
        //   checksum files (common on corporate proxies and private registries).
        RepositoryPolicy trustPolicy =
                new RepositoryPolicy(
                        true,
                        RepositoryPolicy.UPDATE_POLICY_DAILY,
                        RepositoryPolicy.CHECKSUM_POLICY_IGNORE);
        List<RemoteRepository> remoteRepos = new ArrayList<>();
        if (includeMavenCentral) {
            remoteRepos.add(
                    new RemoteRepository.Builder(
                                    "central", "default", "https://repo.maven.apache.org/maven2")
                            .setPolicy(trustPolicy)
                            .build());
        }
        Map<String, RepositoryConfig> distinctByUrl = new LinkedHashMap<>();
        for (RepositoryConfig cfg : extraRepositories) {
            distinctByUrl.putIfAbsent(cfg.url(), cfg);
        }
        for (RepositoryConfig cfg : distinctByUrl.values()) {
            // Match Maven Stage 0 so a shared local repository recognizes the same source.
            RemoteRepository.Builder builder =
                    new RemoteRepository.Builder(
                                    RepositoryIdentity.repositoryId(cfg.url()),
                                    "default",
                                    cfg.url())
                            .setPolicy(trustPolicy);
            if (cfg.username() != null && cfg.password() != null) {
                builder.setAuthentication(
                        new AuthenticationBuilder()
                                .addUsername(cfg.username())
                                .addPassword(cfg.password())
                                .build());
            }
            remoteRepos.add(builder.build());
        }

        return new AetherContext(system, session, remoteRepos);
    }
}
