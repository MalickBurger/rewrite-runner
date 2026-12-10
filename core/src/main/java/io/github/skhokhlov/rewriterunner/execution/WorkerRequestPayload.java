package io.github.skhokhlov.rewriterunner.execution;

import io.github.skhokhlov.rewriterunner.config.RepositoryConfig;
import io.github.skhokhlov.rewriterunner.lst.BuiltinParserProviders;
import io.github.skhokhlov.rewriterunner.lst.ParserRegistration;

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/** Internal API: not part of the supported library surface. */
public record WorkerRequestPayload(
        String requestId,
        String scope,
        String projectDir,
        String activeRecipe,
        List<String> recipeArtifacts,
        @Nullable String rewriteConfig,
        @Nullable String rewriteConfigContent,
        boolean dryRun,
        List<String> excludePaths,
        List<String> plainTextMasks,
        List<String> protectedPaths,
        String cacheDir,
        List<RepositoryConfig> repositories,
        boolean includeMavenCentral,
        int downloadThreads,
        long subprocessRunTimeoutMillis,
        long pluginRunTimeoutMillis,
        long resolverConnectTimeoutMillis,
        long resolverRequestTimeoutMillis,
        List<ParserRegistration> parserRegistrations) {
    public WorkerRequestPayload {
        // NOTE(java-port): Kotlin's non-null properties made Jackson fail the read when a
        // required field was absent; these checks keep that a read-time failure.
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(projectDir, "projectDir");
        Objects.requireNonNull(activeRecipe, "activeRecipe");
        Objects.requireNonNull(recipeArtifacts, "recipeArtifacts");
        Objects.requireNonNull(excludePaths, "excludePaths");
        Objects.requireNonNull(plainTextMasks, "plainTextMasks");
        Objects.requireNonNull(protectedPaths, "protectedPaths");
        Objects.requireNonNull(cacheDir, "cacheDir");
        Objects.requireNonNull(repositories, "repositories");
        // NOTE(java-port): Jackson passes null for an absent property; the Kotlin default applies.
        if (parserRegistrations == null) {
            parserRegistrations = BuiltinParserProviders.registrations();
        }
    }

    /** Default {@code parserRegistrations}: {@link BuiltinParserProviders#registrations()}. */
    public WorkerRequestPayload(
            String requestId,
            String scope,
            String projectDir,
            String activeRecipe,
            List<String> recipeArtifacts,
            @Nullable String rewriteConfig,
            @Nullable String rewriteConfigContent,
            boolean dryRun,
            List<String> excludePaths,
            List<String> plainTextMasks,
            List<String> protectedPaths,
            String cacheDir,
            List<RepositoryConfig> repositories,
            boolean includeMavenCentral,
            int downloadThreads,
            long subprocessRunTimeoutMillis,
            long pluginRunTimeoutMillis,
            long resolverConnectTimeoutMillis,
            long resolverRequestTimeoutMillis) {
        this(
                requestId,
                scope,
                projectDir,
                activeRecipe,
                recipeArtifacts,
                rewriteConfig,
                rewriteConfigContent,
                dryRun,
                excludePaths,
                plainTextMasks,
                protectedPaths,
                cacheDir,
                repositories,
                includeMavenCentral,
                downloadThreads,
                subprocessRunTimeoutMillis,
                pluginRunTimeoutMillis,
                resolverConnectTimeoutMillis,
                resolverRequestTimeoutMillis,
                BuiltinParserProviders.registrations());
    }
}
