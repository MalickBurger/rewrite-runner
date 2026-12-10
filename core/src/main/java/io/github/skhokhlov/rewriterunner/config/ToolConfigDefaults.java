package io.github.skhokhlov.rewriterunner.config;

import java.time.Duration;
import java.util.List;

/** Central defaults used by {@link ToolConfig} and its nested configuration types. */
public final class ToolConfigDefaults {
    private ToolConfigDefaults() {}

    public static final String CACHE_DIR = "~/.rewriterunner/cache";
    public static final boolean INCLUDE_MAVEN_CENTRAL = true;
    public static final int ARTIFACT_DOWNLOAD_THREADS = 5;

    public static final Duration SUBPROCESS_RUN_TIMEOUT = Duration.ofSeconds(120);
    public static final Duration PLUGIN_RUN_TIMEOUT = Duration.ofMinutes(10);
    public static final Duration ARTIFACT_RESOLVER_CONNECT_TIMEOUT = Duration.ofSeconds(30);
    public static final Duration ARTIFACT_RESOLVER_REQUEST_TIMEOUT = Duration.ofSeconds(60);

    public static final String REWRITE_GRADLE_PLUGIN_VERSION =
            BuildPluginVersions.REWRITE_GRADLE_PLUGIN_VERSION;
    public static final String REWRITE_MAVEN_PLUGIN_VERSION =
            BuildPluginVersions.REWRITE_MAVEN_PLUGIN_VERSION;

    public static final List<String> DEFAULT_PLAIN_TEXT_MASKS =
            List.of(
                    "**/.gitattributes",
                    "**/.gitignore",
                    "**/.java-version",
                    "**/.sdkmanrc",
                    "**/[mM]akefile",
                    "**/*.adoc",
                    "**/*.aj",
                    "**/*.bash",
                    "**/*.bat",
                    "**/*.config",
                    "**/*.css",
                    "**/*.env",
                    "**/*.htm*",
                    "**/*.jelly",
                    "**/*.jsp",
                    "**/*.ksh",
                    "**/*.lock",
                    "**/*.md",
                    "**/*.mf",
                    "**/*.qute.java",
                    "**/*.sh",
                    "**/*.sql",
                    "**/*.svg",
                    "**/*.tsx",
                    "**/*.txt",
                    "**/CODEOWNERS",
                    "**/Dockerfile*",
                    "**/gradlew",
                    "**/lombok.config",
                    "**/META-INF/services/**",
                    "**/META-INF/spring.factories",
                    "**/META-INF/spring/**",
                    "**/mvnw");
}
