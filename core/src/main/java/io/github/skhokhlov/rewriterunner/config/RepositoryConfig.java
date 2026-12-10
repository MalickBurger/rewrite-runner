package io.github.skhokhlov.rewriterunner.config;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import org.jspecify.annotations.Nullable;

/**
 * Configuration for a single Maven-compatible remote repository.
 *
 * <p>Forwarded to official build plugins in Stage 0, and used by {@link
 * io.github.skhokhlov.rewriterunner.recipe.RecipeArtifactResolver} and {@link
 * io.github.skhokhlov.rewriterunner.lst.DependencyResolutionStage} when resolving JARs.
 *
 * <p>Environment variable placeholders ({@code ${VAR_NAME}}) in {@code url}, {@code username}, and
 * {@code password} are expanded at load time by {@link ToolConfig#load}.
 *
 * @param url Full URL of the repository (e.g. {@code
 *     https://nexus.example.com/repository/maven-public}).
 * @param username Optional HTTP basic-auth username.
 * @param password Optional HTTP basic-auth password.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record RepositoryConfig(String url, @Nullable String username, @Nullable String password) {
    public RepositoryConfig {
        // NOTE(java-port): Jackson passes null for an absent YAML key; the Kotlin default applies.
        if (url == null) {
            url = "";
        }
    }

    public RepositoryConfig() {
        this("", null, null);
    }

    public RepositoryConfig(String url) {
        this(url, null, null);
    }

    public RepositoryConfig withUrl(String url) {
        return new RepositoryConfig(url, username, password);
    }

    public RepositoryConfig withUsername(@Nullable String username) {
        return new RepositoryConfig(url, username, password);
    }

    public RepositoryConfig withPassword(@Nullable String password) {
        return new RepositoryConfig(url, username, password);
    }
}
