package io.github.skhokhlov.rewriterunner.plugin;

import io.github.skhokhlov.rewriterunner.RepositoryIdentity;
import io.github.skhokhlov.rewriterunner.Unchecked;
import io.github.skhokhlov.rewriterunner.config.RepositoryConfig;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;

/**
 * Private transport for a Maven core extension; never replaces either Maven settings file.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public final class MavenRepositoryIntegration {
    private final Path directory;
    private final List<String> arguments;

    public MavenRepositoryIntegration(
            Path directory, boolean includeMavenCentral, List<RepositoryConfig> repositories) {
        this.directory = directory;
        try {
            Path jar = PluginTempFiles.createPrivateTempFile(directory, "repositories-", ".jar");
            InputStream resource =
                    MavenRepositoryIntegration.class.getResourceAsStream(
                            "/maven-repositories-extension.jar");
            if (resource == null) {
                throw new IllegalArgumentException(
                        "Maven repository extension resource is missing");
            }
            try (InputStream input = resource) {
                try (OutputStream output = Files.newOutputStream(jar)) {
                    input.transferTo(output);
                }
            }
            Path config =
                    PluginTempFiles.createPrivateTempFile(
                            directory, "repositories-", ".properties");
            List<RepositoryConfig> central;
            if (includeMavenCentral) {
                central = List.of(new RepositoryConfig("https://repo.maven.apache.org/maven2"));
            } else {
                central = List.of();
            }
            List<RepositoryConfig> combined = new ArrayList<>(repositories);
            combined.addAll(central);
            List<RepositoryConfig> sources = new ArrayList<>();
            Set<String> seenUrls = new HashSet<>();
            for (RepositoryConfig repo : combined) {
                if (seenUrls.add(repo.url())) {
                    sources.add(repo);
                }
            }
            Properties properties = new Properties();
            properties.setProperty("prefix", "rewrite-runner-" + UUID.randomUUID());
            properties.setProperty("count", String.valueOf(sources.size()));
            for (int index = 0; index < sources.size(); index++) {
                RepositoryConfig repo = sources.get(index);
                URI uri = new URI(repo.url());
                if (!uri.isAbsolute()
                        || uri.getRawUserInfo() != null
                        || uri.getRawQuery() != null
                        || uri.getRawFragment() != null) {
                    throw new MavenRepositoryIntegrationException(
                            "Repository URLs must be absolute and must not contain "
                                    + "credentials, query strings or fragments");
                }
                properties.setProperty(
                        "repo." + index + ".id", RepositoryIdentity.repositoryId(repo.url()));
                properties.setProperty("repo." + index + ".url", repo.url());
                String username = repo.username();
                if (username != null) {
                    properties.setProperty("repo." + index + ".username", username);
                }
                String password = repo.password();
                if (password != null) {
                    properties.setProperty("repo." + index + ".password", password);
                }
            }
            try (OutputStream output = Files.newOutputStream(config)) {
                properties.store(output, null);
            }
            this.arguments =
                    List.of(
                            "-Dmaven.ext.class.path=" + jar.toAbsolutePath(),
                            "-Drewrite.runner.repositories=" + config.toAbsolutePath());
        } catch (IOException | URISyntaxException e) {
            throw Unchecked.rethrow(e);
        }
    }

    public List<String> getArguments() {
        return arguments;
    }

    public boolean getReady() {
        return Files.exists(directory.resolve("repositories-ready"));
    }
}
