package io.github.skhokhlov.rewriterunner.lst.utils;

import io.github.skhokhlov.rewriterunner.RunnerLogger;

import org.apache.maven.model.Dependency;
import org.apache.maven.model.Model;
import org.apache.maven.model.io.xpp3.MavenXpp3Reader;
import org.jspecify.annotations.Nullable;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Best-effort static parsing of Maven and Gradle build descriptors — no subprocess invocations, no
 * network access.
 *
 * <p>Shared by {@link io.github.skhokhlov.rewriterunner.lst.BuildFileParseStage} (Stage 3) for
 * coordinate collection and by {@link io.github.skhokhlov.rewriterunner.lst.LstBuilder} for the
 * {@link io.github.skhokhlov.rewriterunner.lst.LocalRepositoryStage} (Stage 4) coordinate hint and
 * {@link MarkerFactory} for repository URLs.
 *
 * <p><b>Maven:</b> Reads {@code pom.xml} via {@link
 * org.apache.maven.model.io.xpp3.MavenXpp3Reader}. Property-interpolated and BOM-managed versions
 * (e.g. <code>${spring.version}</code>) are silently skipped — they cannot be resolved statically.
 *
 * <p><b>Gradle:</b> Regex-scans {@code build.gradle}/{@code build.gradle.kts} for quoted {@code
 * "g:a:v"} strings and three-argument {@code implementation("g", "a", "v")} forms. Also parses
 * {@code gradle/*.versions.toml} version catalogs, resolving {@code version.ref} aliases against
 * the {@code [versions]} section.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public final class StaticBuildFileParser {
    private static final Pattern INCLUDE_CALL_PATTERN =
            Pattern.compile("(?m)\\binclude\\b\\s*\\(([^)]*)\\)");
    private static final Pattern INCLUDE_NO_PAREN_PATTERN =
            Pattern.compile("(?m)\\binclude\\b\\s+([^\\n]+)");
    private static final Pattern QUOTED_VALUE_PATTERN = Pattern.compile("[\"']([^\"']+)[\"']");
    private static final Pattern REPEATED_COLON_PATTERN = Pattern.compile(":+");
    private static final Pattern SUBPROJECT_PATH_PATTERN =
            Pattern.compile(":[a-zA-Z][\\w.\\-]*(?::[a-zA-Z][\\w.\\-]*)*");
    private static final Pattern COORD_PATTERN =
            Pattern.compile("[\"']([a-zA-Z][\\w.\\-]+:[a-zA-Z][\\w.\\-]+:[\\w.\\-]+)[\"']");
    // runtimeOnly and testRuntimeOnly are excluded — their JARs are not on the compile
    // classpath and are not needed for OpenRewrite type resolution.
    private static final Pattern THREE_ARG_PATTERN =
            Pattern.compile(
                    "(?:implementation|api|compileOnly|testImplementation|testCompileOnly)\\s*\\(\\s*[\"']([^\"']+)[\"']\\s*,\\s*[\"']([^\"']+)[\"']\\s*,\\s*[\"']([^\"']+)[\"']\\s*\\)");
    // Lines that start with a runtime-only configuration keyword are skipped before
    // applying the broad coordPattern so that quoted coordinate strings on those lines
    // are not inadvertently collected.
    private static final Pattern RUNTIME_ONLY_LINE_PATTERN =
            Pattern.compile("^\\s*(?:runtimeOnly|testRuntimeOnly|runtime|testRuntime)\\b");
    private static final Pattern CATALOG_SECTION_PATTERN = Pattern.compile("\\[(\\w+)]");
    private static final Pattern CATALOG_VERSION_PATTERN =
            Pattern.compile("^([\\w.\\-]+)\\s*=\\s*\"([^\"]+)");
    private static final Pattern CATALOG_LITERAL_PATTERN =
            Pattern.compile(
                    "^[\\w.\\-]+\\s*=\\s*\"([a-zA-Z][\\w.\\-]+:[a-zA-Z][\\w.\\-]+:[\\w.\\-]+)");
    private static final Pattern CATALOG_MODULE_PATTERN =
            Pattern.compile("module\\s*=\\s*\"([a-zA-Z][\\w.\\-]+:[a-zA-Z][\\w.\\-]+)");
    private static final Pattern CATALOG_GROUP_PATTERN =
            Pattern.compile("group\\s*=\\s*\"([^\"]+)");
    private static final Pattern CATALOG_NAME_PATTERN = Pattern.compile("name\\s*=\\s*\"([^\"]+)");
    private static final Pattern CATALOG_VERSION_REF_PATTERN =
            Pattern.compile("version\\.ref\\s*=\\s*\"([^\"]+)");
    private static final Pattern CATALOG_INLINE_VERSION_PATTERN =
            Pattern.compile("version\\s*=\\s*\"([^\"]+)");
    private static final Pattern MAVEN_REPOSITORY_URL_PATTERN =
            Pattern.compile("maven\\s*\\{[^}]*url\\s*[=:]\\s*[\"']([^\"']+)[\"']");

    private final RunnerLogger logger;

    public StaticBuildFileParser(RunnerLogger logger) {
        this.logger = logger;
    }

    // ─── Maven ────────────────────────────────────────────────────────────────

    /**
     * Parses the {@code pom.xml} in {@code projectDir} and returns compile-time dependency
     * coordinates. Includes {@code compile} (default), {@code provided}, and {@code test} scoped
     * dependencies so that OpenRewrite can resolve types in both main and test source sets; {@code
     * provided} deps supply compile-time types even though they are not bundled at runtime. Skips
     * {@code runtime}- and {@code system}-scoped dependencies and any dependency whose version is
     * absent or uses property interpolation (<code>${...}</code>).
     */
    public List<String> parseMavenDependencies(Path projectDir) {
        Path pomFile = projectDir.resolve("pom.xml");
        try {
            Model model;
            try (InputStream it = new FileInputStream(pomFile.toFile())) {
                model = new MavenXpp3Reader().read(it);
            }
            List<String> coordinates = new ArrayList<>();
            for (Dependency dep : model.getDependencies()) {
                if (Arrays.asList("runtime", "system").contains(dep.getScope())) {
                    continue;
                }
                String version = dep.getVersion();
                if (version == null || version.isBlank() || version.startsWith("${")) {
                    continue;
                }
                coordinates.add(dep.getGroupId() + ":" + dep.getArtifactId() + ":" + version);
            }
            return coordinates;
        } catch (Exception e) {
            logger.warn("Failed to parse pom.xml: " + e.getMessage());
            return List.of();
        }
    }

    // ─── Gradle subproject discovery ──────────────────────────────────────────

    /**
     * Discovers subproject paths declared via {@code include()} in {@code settings.gradle} or
     * {@code settings.gradle.kts}. Returns paths such as {@code [":module1", ":module2"]}.
     */
    public List<String> discoverSubprojects(Path projectDir) {
        Path settingsFile = ProcessRunner.findSettingsFile(projectDir);
        if (settingsFile == null) {
            return List.of();
        }
        try {
            String text = readText(settingsFile.toFile());
            Set<String> discovered = new LinkedHashSet<>();

            // Kotlin/Groovy forms with parentheses, e.g. include(":api"), include("api", "core")
            Matcher includeCall = INCLUDE_CALL_PATTERN.matcher(text);
            while (includeCall.find()) {
                String args = groupValue(includeCall, 1);
                addNormalizedSubprojectPaths(extractQuotedValues(args), discovered);
            }

            // Groovy form without parentheses, e.g. include ':service', ':common'
            Matcher includeNoParen = INCLUDE_NO_PAREN_PATTERN.matcher(text);
            while (includeNoParen.find()) {
                String args = groupValue(includeNoParen, 1);
                addNormalizedSubprojectPaths(extractQuotedValues(args), discovered);
            }

            return new ArrayList<>(discovered);
        } catch (Exception e) {
            logger.warn("Failed to parse settings file for subprojects: " + e.getMessage());
            return List.of();
        }
    }

    /** Kotlin's {@code mapNotNullTo(discovered, ::normalizeSubprojectPath)}. */
    private void addNormalizedSubprojectPaths(List<String> values, Set<String> discovered) {
        for (String value : values) {
            String normalized = normalizeSubprojectPath(value);
            if (normalized != null) {
                discovered.add(normalized);
            }
        }
    }

    private List<String> extractQuotedValues(String input) {
        List<String> values = new ArrayList<>();
        Matcher matcher = QUOTED_VALUE_PATTERN.matcher(input);
        while (matcher.find()) {
            values.add(groupValue(matcher, 1));
        }
        return values;
    }

    private @Nullable String normalizeSubprojectPath(String raw) {
        String value = raw.strip();
        if (value.isEmpty()) {
            return null;
        }

        value = value.replace('/', ':');
        if (!value.startsWith(":")) {
            value = ":" + value;
        }
        value = REPEATED_COLON_PATTERN.matcher(value).replaceAll(":");

        return SUBPROJECT_PATH_PATTERN.matcher(value).matches() ? value : null;
    }

    // ─── Gradle static parsing ─────────────────────────────────────────────────

    /**
     * Best-effort static regex parse of {@code build.gradle} / {@code build.gradle.kts} files for
     * the root project and all declared subprojects, combined with coordinates from any Gradle
     * version catalog files found under {@code gradle/*.versions.toml}.
     *
     * <p><b>Limitations:</b> Dynamic expressions (computed version strings, BOM-managed versions
     * not declared in a catalog) will be absent.
     */
    public List<String> parseGradleDependenciesStatically(Path projectDir) {
        List<Path> subprojectDirs = new ArrayList<>();
        for (String subprojectPath : discoverSubprojects(projectDir)) {
            subprojectDirs.add(
                    projectDir.resolve(trimStartColons(subprojectPath).replace(':', '/')));
        }
        List<Path> buildDirs = new ArrayList<>();
        buildDirs.add(projectDir);
        buildDirs.addAll(subprojectDirs);

        List<String> coordinates = new ArrayList<>();
        for (Path dir : buildDirs) {
            Path buildFile = ProcessRunner.findBuildFile(dir);
            if (buildFile == null) {
                continue;
            }
            logger.debug("Stage 3: statically parsing " + buildFile.toAbsolutePath());
            try {
                String text = readText(buildFile.toFile());
                List<String> compileTimeLines = new ArrayList<>();
                for (String line : text.split("\r\n|\n|\r", -1)) {
                    if (!RUNTIME_ONLY_LINE_PATTERN.matcher(line).find()) {
                        compileTimeLines.add(line);
                    }
                }
                String compileTimeText = String.join("\n", compileTimeLines);
                Matcher coordMatcher = COORD_PATTERN.matcher(compileTimeText);
                while (coordMatcher.find()) {
                    String coord = groupValue(coordMatcher, 1);
                    if (!coord.contains("bom") && !coord.contains("platform")) {
                        coordinates.add(coord);
                    }
                }
                Matcher threeArgMatcher = THREE_ARG_PATTERN.matcher(text);
                while (threeArgMatcher.find()) {
                    coordinates.add(
                            groupValue(threeArgMatcher, 1)
                                    + ":"
                                    + groupValue(threeArgMatcher, 2)
                                    + ":"
                                    + groupValue(threeArgMatcher, 3));
                }
            } catch (Exception e) {
                logger.warn(
                        "Failed to parse Gradle build file "
                                + buildFile.getFileName()
                                + ": "
                                + e.getMessage());
            }
        }

        coordinates.addAll(parseVersionCatalogs(projectDir));

        List<String> distinct = coordinates.stream().distinct().toList();
        logger.debug(
                "Stage 3: static parsing found "
                        + distinct.size()
                        + " unique coordinate(s) across "
                        + buildDirs.size()
                        + " build file(s) + version catalog(s)");
        return distinct;
    }

    // ─── Version catalog parsing ───────────────────────────────────────────────

    /**
     * Parses all {@code *.versions.toml} files under {@code <projectDir>/gradle/} and returns
     * fully-resolved {@code groupId:artifactId:version} coordinates from the {@code [libraries]}
     * section.
     */
    public List<String> parseVersionCatalogs(Path projectDir) {
        Path gradleDir = projectDir.resolve("gradle");
        if (!Files.exists(gradleDir)) {
            return List.of();
        }

        File[] catalogFileArray =
                gradleDir
                        .toFile()
                        .listFiles(f -> f.isFile() && f.getName().endsWith(".versions.toml"));
        if (catalogFileArray == null) {
            return List.of();
        }
        List<File> catalogFiles = Arrays.asList(catalogFileArray);

        List<String> coordinates = new ArrayList<>();
        for (File catalogFile : catalogFiles) {
            logger.debug("Stage 3: parsing version catalog " + catalogFile.getAbsolutePath());
            try {
                coordinates.addAll(parseCatalogFile(catalogFile.toPath()));
            } catch (Exception e) {
                logger.warn(
                        "Failed to parse version catalog "
                                + catalogFile.getName()
                                + ": "
                                + e.getMessage());
            }
        }
        return coordinates.stream().distinct().toList();
    }

    private List<String> parseCatalogFile(Path file) throws IOException {
        Map<String, String> versions = new LinkedHashMap<>();
        List<String> coordinates = new ArrayList<>();
        String section = "";

        for (String rawLine : readLines(file.toFile())) {
            String line = rawLine.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }

            if (line.startsWith("[")) {
                String found = findGroup1(CATALOG_SECTION_PATTERN, line);
                section = found != null ? found : "";
                continue;
            }

            if (section.equals("versions")) {
                Matcher m = CATALOG_VERSION_PATTERN.matcher(line);
                if (!m.find()) {
                    continue;
                }
                versions.put(groupValue(m, 1), groupValue(m, 2));
            } else if (section.equals("libraries")) {
                String entry = parseCatalogLibraryEntry(line, versions);
                if (entry != null) {
                    coordinates.add(entry);
                }
            }
        }
        return coordinates;
    }

    /**
     * Parses a single {@code [libraries]} entry from a version catalog TOML file. Returns {@code
     * null} when the version cannot be determined (BOM-managed or rich constraint).
     *
     * <p>Internal API: not part of the supported library surface.
     */
    public @Nullable String parseCatalogLibraryEntry(String line, Map<String, String> versions) {
        // Form: string literal with all three parts
        Matcher literal = CATALOG_LITERAL_PATTERN.matcher(line);
        if (literal.find()) {
            return groupValue(literal, 1);
        }

        String groupArtifact = findGroup1(CATALOG_MODULE_PATTERN, line);
        if (groupArtifact == null) {
            String g = findGroup1(CATALOG_GROUP_PATTERN, line);
            String n = findGroup1(CATALOG_NAME_PATTERN, line);
            groupArtifact = g != null && n != null ? g + ":" + n : null;
        }
        if (groupArtifact == null) {
            return null;
        }

        // Prefer version.ref (resolves via [versions] map), fall back to inline version = "..."
        String versionRef = findGroup1(CATALOG_VERSION_REF_PATTERN, line);
        String version = versionRef != null ? versions.get(versionRef) : null;
        if (version == null) {
            version = findGroup1(CATALOG_INLINE_VERSION_PATTERN, line);
        }
        if (version == null) {
            return null;
        }

        return groupArtifact + ":" + version;
    }

    // ─── Repository URL parsing ───────────────────────────────────────────────

    /** {@link #parseRepositoryUrls(Path, String)} reading the build file from disk. */
    public List<String> parseRepositoryUrls(Path projectDir) {
        return parseRepositoryUrls(projectDir, null);
    }

    /**
     * Parses repository URLs from a Gradle build file using regex. Recognises {@code
     * mavenCentral()}, {@code google()}, and explicit {@code maven { url = "..." }} blocks.
     *
     * @param buildFileContent Pre-read build file text; when non-null, skips the disk read.
     */
    public List<String> parseRepositoryUrls(Path projectDir, @Nullable String buildFileContent) {
        try {
            String text = buildFileContent;
            if (text == null) {
                Path buildFile = ProcessRunner.findBuildFile(projectDir);
                if (buildFile != null) {
                    text = readText(buildFile.toFile());
                }
            }
            if (text == null) {
                return List.of();
            }
            List<String> urls = new ArrayList<>();
            if (text.contains("mavenCentral()")) {
                urls.add("https://repo.maven.apache.org/maven2");
            }
            if (text.contains("google()")) {
                urls.add("https://dl.google.com/dl/android/maven2");
            }
            Matcher matcher = MAVEN_REPOSITORY_URL_PATTERN.matcher(text);
            while (matcher.find()) {
                urls.add(groupValue(matcher, 1));
            }
            return urls.stream().distinct().toList();
        } catch (Exception e) {
            logger.warn("Failed to parse repository URLs from build file: " + e.getMessage());
            return List.of();
        }
    }

    /** Kotlin's {@code trimStart(':')}. */
    private static String trimStartColons(String value) {
        int start = 0;
        while (start < value.length() && value.charAt(start) == ':') {
            start++;
        }
        return value.substring(start);
    }

    /**
     * Kotlin's {@code MatchResult.groupValues[group]}: {@code ""} for a non-participating group.
     */
    private static String groupValue(Matcher matcher, int group) {
        String value = matcher.group(group);
        return value != null ? value : "";
    }

    /** Kotlin's {@code Regex.find(input)?.groupValues?.get(1)}. */
    private static @Nullable String findGroup1(Pattern pattern, String input) {
        Matcher matcher = pattern.matcher(input);
        return matcher.find() ? groupValue(matcher, 1) : null;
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

    /**
     * Kotlin's {@code File.readLines()}: {@link BufferedReader#readLine()} semantics over a lenient
     * UTF-8 reader, all lines read before any is processed.
     */
    private static List<String> readLines(File file) throws IOException {
        List<String> lines = new ArrayList<>();
        try (BufferedReader reader =
                new BufferedReader(
                        new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                lines.add(line);
            }
        }
        return lines;
    }
}
