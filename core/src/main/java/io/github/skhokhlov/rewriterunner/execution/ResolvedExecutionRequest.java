package io.github.skhokhlov.rewriterunner.execution;

import io.github.skhokhlov.rewriterunner.apply.ChangeWriter;
import io.github.skhokhlov.rewriterunner.config.RepositoryConfig;
import io.github.skhokhlov.rewriterunner.config.ToolConfig;
import io.github.skhokhlov.rewriterunner.lst.BuiltinParserProviders;
import io.github.skhokhlov.rewriterunner.lst.ParserRegistration;

import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;

/**
 * Fully resolved work handed to either the in-process engine or the forked worker.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public record ResolvedExecutionRequest(
        String requestId,
        WorkerScope scope,
        Path projectDir,
        String activeRecipe,
        List<String> recipeArtifacts,
        @Nullable Path rewriteConfig,
        @Nullable String rewriteConfigContent,
        boolean dryRun,
        List<String> excludePaths,
        List<String> plainTextMasks,
        Set<String> protectedPaths,
        ToolConfig toolConfig,
        Path cacheDir,
        List<RepositoryConfig> repositories,
        boolean includeMavenCentral,
        int downloadThreads,
        Duration resolverConnectTimeout,
        Duration resolverRequestTimeout,
        @Nullable ChangeWriter changeWriter,
        List<ParserRegistration> parserRegistrations) {
    /** Default change writer ({@code null}) and the built-in parser registrations. */
    public ResolvedExecutionRequest(
            String requestId,
            WorkerScope scope,
            Path projectDir,
            String activeRecipe,
            List<String> recipeArtifacts,
            @Nullable Path rewriteConfig,
            @Nullable String rewriteConfigContent,
            boolean dryRun,
            List<String> excludePaths,
            List<String> plainTextMasks,
            Set<String> protectedPaths,
            ToolConfig toolConfig,
            Path cacheDir,
            List<RepositoryConfig> repositories,
            boolean includeMavenCentral,
            int downloadThreads,
            Duration resolverConnectTimeout,
            Duration resolverRequestTimeout) {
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
                toolConfig,
                cacheDir,
                repositories,
                includeMavenCentral,
                downloadThreads,
                resolverConnectTimeout,
                resolverRequestTimeout,
                null,
                BuiltinParserProviders.registrations());
    }

    /** Default change writer ({@code null}) with explicit parser registrations. */
    public ResolvedExecutionRequest(
            String requestId,
            WorkerScope scope,
            Path projectDir,
            String activeRecipe,
            List<String> recipeArtifacts,
            @Nullable Path rewriteConfig,
            @Nullable String rewriteConfigContent,
            boolean dryRun,
            List<String> excludePaths,
            List<String> plainTextMasks,
            Set<String> protectedPaths,
            ToolConfig toolConfig,
            Path cacheDir,
            List<RepositoryConfig> repositories,
            boolean includeMavenCentral,
            int downloadThreads,
            Duration resolverConnectTimeout,
            Duration resolverRequestTimeout,
            List<ParserRegistration> parserRegistrations) {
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
                toolConfig,
                cacheDir,
                repositories,
                includeMavenCentral,
                downloadThreads,
                resolverConnectTimeout,
                resolverRequestTimeout,
                null,
                parserRegistrations);
    }
}
