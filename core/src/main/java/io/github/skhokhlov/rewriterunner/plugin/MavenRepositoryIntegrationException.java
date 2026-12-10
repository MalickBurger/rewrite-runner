package io.github.skhokhlov.rewriterunner.plugin;

/** Internal API: not part of the supported library surface. */
public final class MavenRepositoryIntegrationException extends IllegalArgumentException {
    public MavenRepositoryIntegrationException(String message) {
        super(message);
    }
}
