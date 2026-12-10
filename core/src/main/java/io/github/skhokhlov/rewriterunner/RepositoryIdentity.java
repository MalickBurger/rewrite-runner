package io.github.skhokhlov.rewriterunner;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Source identity shared by Maven Stage 0 and the runner's artifact resolvers.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public final class RepositoryIdentity {
    private RepositoryIdentity() {}

    public static String repositoryId(String url) {
        if (url.equals("https://repo.maven.apache.org/maven2")) {
            return "central";
        }
        return "rewrite-runner-repo-"
                + HexFormat.of().formatHex(sha256().digest(url.getBytes(StandardCharsets.UTF_8)));
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw Unchecked.rethrow(e);
        }
    }
}
