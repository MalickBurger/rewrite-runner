package io.github.skhokhlov.rewriterunner;

import org.eclipse.aether.artifact.DefaultArtifact;
import org.jspecify.annotations.Nullable;

/**
 * Safe construction of {@link DefaultArtifact} from a {@code groupId:artifactId[:version]}
 * coordinate.
 *
 * <p>{@code DefaultArtifact} throws an unchecked {@link IllegalArgumentException} (cause: {@link
 * java.net.URISyntaxException}) when the coordinate string contains a character that is illegal in
 * a URI — Aether builds a URI internally from the coordinate, and any malformed input there aborts
 * an entire classpath resolution or recipe load.
 *
 * <p>This helper catches that failure so callers can skip bad coordinates and record them via
 * {@link ParseFailure} instead of crashing. It does not validate semantic correctness beyond what
 * {@code DefaultArtifact} already enforces.
 */
public final class MavenCoordinates {
    private MavenCoordinates() {}

    /**
     * @return a {@link DefaultArtifact} for {@code coordinate}, or {@code null} when the coordinate
     *     contains a character illegal in a URI or is otherwise rejected by {@code
     *     DefaultArtifact}'s constructor.
     */
    public static @Nullable DefaultArtifact tryParse(String coordinate) {
        try {
            return new DefaultArtifact(coordinate);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }
}
