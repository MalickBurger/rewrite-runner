package io.github.skhokhlov.rewriterunner.lst.utils;

import io.github.skhokhlov.rewriterunner.RunnerLogger;

import org.apache.maven.model.Build;
import org.apache.maven.model.Model;
import org.apache.maven.model.Plugin;
import org.apache.maven.model.io.xpp3.MavenXpp3Reader;
import org.codehaus.plexus.util.xml.Xpp3Dom;
import org.jspecify.annotations.Nullable;
import org.openrewrite.java.marker.JavaVersion;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Detects Java and Kotlin JVM target versions for source files by walking up the directory tree
 * toward the project root.
 *
 * <p>Walk-up algorithm — starting from the source file's immediate parent, each directory is
 * examined for a build descriptor ({@code pom.xml}, {@code build.gradle.kts}, {@code
 * build.gradle}).
 *
 * <ul>
 *   <li>Maven: plugin {@code <release>} > plugin {@code <source>}/{@code <target>} > {@code
 *       <properties>} entries.
 *   <li>Gradle: {@code compileJava.options.release} > {@code sourceCompatibility}/{@code
 *       targetCompatibility} > {@code jvmToolchain()} / {@code JavaLanguageVersion.of()}.
 * </ul>
 *
 * <p>If no explicit version is found in the full ancestor chain the running JVM's major version is
 * used as fallback.
 *
 * <p>Results are cached per directory so each build file is read at most once per invocation.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public final class VersionDetector {
    private static final Pattern JVM_TARGET_PATTERN =
            Pattern.compile(
                    "jvmTarget\\s*(?:[=:]\\s*|\\.set\\s*\\(\\s*)"
                        + "(?:(?:\\w+\\.)*JvmTarget\\.JVM_(?:1_)?)?[\"']?(?:1\\.)?(\\d+)[\"']?");
    private static final Pattern SOURCE_PATTERN =
            Pattern.compile(
                    "sourceCompatibility\\s*[=:]\\s*(?:JavaVersion\\.VERSION_(?:1_)?)?['\"]?(?:1\\.)?(\\d+)['\"]?");
    private static final Pattern TARGET_PATTERN =
            Pattern.compile(
                    "targetCompatibility\\s*[=:]\\s*(?:JavaVersion\\.VERSION_(?:1_)?)?['\"]?(?:1\\.)?(\\d+)['\"]?");
    private static final Pattern JVM_TOOLCHAIN_PATTERN =
            Pattern.compile("jvmToolchain\\s*\\(\\s*(\\d+)\\s*\\)");
    private static final Pattern JAVA_TOOLCHAIN_PATTERN =
            Pattern.compile("JavaLanguageVersion\\.of\\s*\\(\\s*(\\d+)\\s*\\)");
    private static final Pattern RELEASE_PATTERN =
            Pattern.compile("[.\\s]release\\s*[=.(]\\s*(\\d+)");
    private static final Pattern GRADLE_WRAPPER_VERSION_PATTERN =
            Pattern.compile("gradle-(\\d+\\.\\d+(?:\\.\\d+)?(?:-[a-zA-Z]+-\\d+)?)-(?:bin|all)");

    /**
     * A {@code (source, target)} version pair, as returned by {@link #detectJavaVersionForFile} and
     * {@link #detectKotlinVersionForFile} and stored in their per-directory caches.
     *
     * <p>NOTE(java-port): replaces Kotlin's {@code Pair<String, String>}; it is public because it
     * appears in the signatures {@code LstBuilder} calls.
     *
     * @param source The source compatibility version (Kotlin {@code Pair.first}).
     * @param target The target compatibility version (Kotlin {@code Pair.second}).
     */
    public record VersionPair(String source, String target) {}

    private final RunnerLogger logger;

    public VersionDetector(RunnerLogger logger) {
        this.logger = logger;
    }

    /**
     * Creates a {@link org.openrewrite.java.marker.JavaVersion} marker with the given source/target
     * version strings.
     */
    public JavaVersion buildJavaVersionMarker(String source, String target) {
        String createdBy = System.getProperty("java.runtime.version");
        if (createdBy == null) {
            createdBy = System.getProperty("java.version");
        }
        if (createdBy == null) {
            createdBy = "";
        }
        String vmVendor = System.getProperty("java.vm.vendor");
        if (vmVendor == null) {
            vmVendor = "";
        }
        return new JavaVersion(UUID.randomUUID(), createdBy, vmVendor, source, target);
    }

    /**
     * Detects the Java source/target version for a specific source file by walking up its directory
     * tree until a build file with an explicit Java version is found.
     */
    public VersionPair detectJavaVersionForFile(
            Path absFilePath, Path projectDir, Map<Path, @Nullable VersionPair> cache) {
        return walkUpForVersion(
                absFilePath,
                projectDir,
                cache,
                this::detectMavenJavaVersion,
                this::detectGradleJavaVersion);
    }

    /**
     * Detects the JVM target version for a Kotlin source file by walking up its directory tree
     * toward {@code projectDir}, using {@link #detectMavenKotlinVersion} and {@link
     * #detectGradleKotlinVersion} at each level.
     */
    public VersionPair detectKotlinVersionForFile(
            Path absFilePath, Path projectDir, Map<Path, @Nullable VersionPair> cache) {
        return walkUpForVersion(
                absFilePath,
                projectDir,
                cache,
                this::detectMavenKotlinVersion,
                this::detectGradleKotlinVersion);
    }

    private VersionPair walkUpForVersion(
            Path absFilePath,
            Path projectDir,
            Map<Path, @Nullable VersionPair> cache,
            Function<Path, @Nullable VersionPair> mavenDetector,
            Function<Path, @Nullable VersionPair> gradleDetector) {
        String javaVersion = System.getProperty("java.version");
        String jvmMajor = normalizeJvmVersion(javaVersion != null ? javaVersion : "");
        VersionPair fallback = new VersionPair(jvmMajor, jvmMajor);

        @Nullable Path dir = absFilePath.getParent();
        while (dir != null && dir.startsWith(projectDir)) {
            if (cache.containsKey(dir)) {
                VersionPair cached = cache.get(dir);
                if (cached != null) {
                    return cached;
                }
                // null → build file here but no explicit version; keep walking up
            } else {
                Path pomFile = dir.resolve("pom.xml");
                Path buildFile = ProcessRunner.findBuildFile(dir);
                @Nullable VersionPair detected;
                if (Files.exists(pomFile)) {
                    detected = mavenDetector.apply(dir);
                } else if (buildFile != null) {
                    detected = gradleDetector.apply(buildFile);
                } else {
                    if (dir.equals(projectDir)) {
                        break;
                    }
                    dir = dir.getParent();
                    continue;
                }
                cache.put(dir, detected);
                if (detected != null) {
                    return detected;
                }
            }
            if (dir.equals(projectDir)) {
                break;
            }
            dir = dir.getParent();
        }
        return fallback;
    }

    /**
     * Extracts the JVM target version for Kotlin from Maven's {@code kotlin-maven-plugin} {@code
     * <jvmTarget>} configuration, then falls back to {@link #detectMavenJavaVersion}.
     */
    private @Nullable VersionPair detectMavenKotlinVersion(Path dir) {
        try {
            Model model;
            try (InputStream it = new FileInputStream(dir.resolve("pom.xml").toFile())) {
                model = new MavenXpp3Reader().read(it);
            }
            Plugin kotlinPlugin = findPlugin(model, "kotlin-maven-plugin");
            Xpp3Dom dom =
                    kotlinPlugin != null && kotlinPlugin.getConfiguration() instanceof Xpp3Dom d
                            ? d
                            : null;
            Xpp3Dom jvmTargetChild = dom != null ? dom.getChild("jvmTarget") : null;
            String jvmTarget =
                    explicitValue(jvmTargetChild != null ? jvmTargetChild.getValue() : null);
            if (jvmTarget != null) {
                String v = normalizeJvmVersion(jvmTarget);
                return new VersionPair(v, v);
            }
            return detectMavenJavaVersion(dir);
        } catch (Exception e) {
            logger.warn("Failed to detect Kotlin JVM target from pom.xml: " + e.getMessage());
            return null;
        }
    }

    /**
     * Extracts the JVM target version for Kotlin from a Gradle build file.
     *
     * <p>Checks {@code kotlinOptions.jvmTarget} / {@code JvmTarget.JVM_N} first, then delegates to
     * {@link #detectGradleJavaVersion} for shared settings.
     */
    private @Nullable VersionPair detectGradleKotlinVersion(Path buildFile) {
        try {
            String text = readText(buildFile.toFile());
            String jvmTarget = findGroup1(JVM_TARGET_PATTERN, text);
            if (jvmTarget != null) {
                return new VersionPair(jvmTarget, jvmTarget);
            } else {
                return detectGradleJavaVersion(buildFile);
            }
        } catch (Exception e) {
            logger.warn(
                    "Failed to detect Kotlin JVM target from Gradle build file: " + e.getMessage());
            return null;
        }
    }

    /**
     * Extracts Java source/target version from Maven's maven-compiler-plugin. Priority: plugin
     * {@code <release>} > plugin {@code <source>}/{@code <target>} > project properties.
     */
    private @Nullable VersionPair detectMavenJavaVersion(Path projectDir) {
        try {
            Model model;
            try (InputStream it = new FileInputStream(projectDir.resolve("pom.xml").toFile())) {
                model = new MavenXpp3Reader().read(it);
            }

            Plugin compilerPlugin = findPlugin(model, "maven-compiler-plugin");
            Xpp3Dom dom =
                    compilerPlugin != null && compilerPlugin.getConfiguration() instanceof Xpp3Dom d
                            ? d
                            : null;
            if (dom != null) {
                String release = explicitValue(childValue(dom, "release"));
                if (release != null) {
                    String v = normalizeJvmVersion(release);
                    return new VersionPair(v, v);
                }

                String source = explicitValue(childValue(dom, "source"));
                String target = explicitValue(childValue(dom, "target"));
                if (source != null || target != null) {
                    return new VersionPair(
                            normalizeJvmVersion(firstNonNull(source, target)),
                            normalizeJvmVersion(firstNonNull(target, source)));
                }
            }

            Properties props = model.getProperties();
            String propsRelease = notBlank(props.get("maven.compiler.release"));
            if (propsRelease != null) {
                String v = normalizeJvmVersion(propsRelease);
                return new VersionPair(v, v);
            }

            String propsSource = notBlank(props.get("maven.compiler.source"));
            String propsTarget = notBlank(props.get("maven.compiler.target"));
            if (propsSource != null || propsTarget != null) {
                return new VersionPair(
                        normalizeJvmVersion(firstNonNull(propsSource, propsTarget)),
                        normalizeJvmVersion(firstNonNull(propsTarget, propsSource)));
            }

            return null;
        } catch (Exception e) {
            logger.warn("Failed to detect Java version from pom.xml: " + e.getMessage());
            return null;
        }
    }

    /**
     * Extracts Java source/target version from a Gradle build file via regex. Handles Groovy DSL
     * and Kotlin DSL forms of {@code sourceCompatibility}, {@code jvmToolchain}, {@code
     * JavaLanguageVersion.of()}, and {@code compileJava.options.release}.
     */
    private @Nullable VersionPair detectGradleJavaVersion(Path buildFile) {
        try {
            String text = readText(buildFile.toFile());

            String source = findGroup1(SOURCE_PATTERN, text);
            String target = findGroup1(TARGET_PATTERN, text);
            String toolchain = findGroup1(JVM_TOOLCHAIN_PATTERN, text);
            if (toolchain == null) {
                toolchain = findGroup1(JAVA_TOOLCHAIN_PATTERN, text);
            }
            String release = findGroup1(RELEASE_PATTERN, text);

            if (release != null) {
                return new VersionPair(release, release);
            } else if (source != null || target != null) {
                return new VersionPair(firstNonNull(source, target), firstNonNull(target, source));
            } else if (toolchain != null) {
                return new VersionPair(toolchain, toolchain);
            } else {
                return null;
            }
        } catch (Exception e) {
            logger.warn("Failed to detect Java version from Gradle build file: " + e.getMessage());
            return null;
        }
    }

    /**
     * Parses the Gradle version string from {@code gradle-wrapper.properties}. Extracts the version
     * from the {@code distributionUrl} value, e.g. {@code
     * https://services.gradle.org/distributions/gradle-8.7-bin.zip} → {@code "8.7"}.
     *
     * <p>Internal API: not part of the supported library surface.
     */
    public @Nullable String parseGradleVersionFromWrapper(Path wrapperProps) {
        try {
            Properties props = new Properties();
            try (InputStream it = new FileInputStream(wrapperProps.toFile())) {
                props.load(it);
            }
            String url = props.getProperty("distributionUrl");
            if (url == null) {
                return null;
            }
            return findGroup1(GRADLE_WRAPPER_VERSION_PATTERN, url);
        } catch (Exception e) {
            logger.warn("Failed to parse Gradle wrapper properties: " + e.getMessage());
            return null;
        }
    }

    /**
     * Converts JVM version strings like "1.8.0_xxx" → "8", "21.0.1" → "21".
     *
     * <p>Internal API: not part of the supported library surface.
     */
    public String normalizeJvmVersion(String version) {
        String v = version.startsWith("1.") ? version.substring("1.".length()) : version;
        int dot = v.indexOf('.');
        return dot == -1 ? v : v.substring(0, dot);
    }

    /** Kotlin's {@code model.build?.plugins?.find { it.artifactId == artifactId }}. */
    private static @Nullable Plugin findPlugin(Model model, String artifactId) {
        Build build = model.getBuild();
        if (build == null) {
            return null;
        }
        List<Plugin> plugins = build.getPlugins();
        if (plugins == null) {
            return null;
        }
        for (Plugin plugin : plugins) {
            if (Objects.equals(plugin.getArtifactId(), artifactId)) {
                return plugin;
            }
        }
        return null;
    }

    /** Kotlin's {@code dom.getChild(name)?.value}. */
    private static @Nullable String childValue(Xpp3Dom dom, String name) {
        Xpp3Dom child = dom.getChild(name);
        return child != null ? child.getValue() : null;
    }

    /**
     * Kotlin's {@code value?.takeIf { ... }} keeping a non-blank value that is not a Maven property
     * reference (dollar sign plus opening brace).
     */
    private static @Nullable String explicitValue(@Nullable String value) {
        return value != null && !value.isBlank() && !value.startsWith("${") ? value : null;
    }

    /** Kotlin's {@code value?.toString()?.takeIf { it.isNotBlank() }}. */
    private static @Nullable String notBlank(@Nullable Object value) {
        if (value == null) {
            return null;
        }
        String text = value.toString();
        return !text.isBlank() ? text : null;
    }

    /** Kotlin's {@code a ?: b ?: ""}. */
    private static String firstNonNull(@Nullable String a, @Nullable String b) {
        if (a != null) {
            return a;
        }
        return b != null ? b : "";
    }

    /** Kotlin's {@code Regex.find(input)?.groupValues?.get(1)}. */
    private static @Nullable String findGroup1(Pattern pattern, String input) {
        Matcher matcher = pattern.matcher(input);
        if (!matcher.find()) {
            return null;
        }
        String value = matcher.group(1);
        return value != null ? value : "";
    }

    /**
     * Kotlin's {@code File.readText()}: reads through a {@link FileInputStream} (so a missing file
     * raises the same {@code FileNotFoundException} message) and decodes UTF-8 leniently.
     */
    private static String readText(File file) throws IOException {
        try (InputStream input = new FileInputStream(file)) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
