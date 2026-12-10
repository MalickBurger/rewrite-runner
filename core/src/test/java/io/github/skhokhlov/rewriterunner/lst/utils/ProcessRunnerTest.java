package io.github.skhokhlov.rewriterunner.lst.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.NoOpRunnerLogger;
import io.github.skhokhlov.rewriterunner.RunnerLogger;
import io.github.skhokhlov.rewriterunner.config.ToolConfigDefaults;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

class ProcessRunnerTest {
    private Path projectDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("prt-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
    }

    private Set<UnitPath> unitPaths(List<BuildUnit> units) {
        return units.stream()
                .map(unit ->
                        new UnitPath(
                                unit.tool(),
                                projectDir.relativize(unit.dir()).toString().replace('\\', '/')))
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private List<UnitPath> orderedUnitPaths(List<BuildUnit> units) {
        return units.stream()
                .map(unit ->
                        new UnitPath(
                                unit.tool(),
                                projectDir.relativize(unit.dir()).toString().replace('\\', '/')))
                .toList();
    }

    private Path mkdir(String relative) throws IOException {
        Path dir = projectDir.resolve(relative);
        Files.createDirectories(dir);
        return dir;
    }

    @Test
    @DisplayName("runProcess forwards env entries to the child process")
    void runProcessForwardsEnvEntriesToTheChildProcess() throws Exception {
        Path outFile = projectDir.resolve("env-out.txt");
        Integer exit =
                ProcessRunner.runProcess(
                        projectDir,
                        List.of("sh", "-c", "printf '%s' \"$RR_TEST_ENV\" > env-out.txt"),
                        null,
                        null,
                        ToolConfigDefaults.SUBPROCESS_RUN_TIMEOUT,
                        "processTimeout",
                        Map.of("RR_TEST_ENV", "injected-value"),
                        NoOpRunnerLogger.INSTANCE);

        assertEquals(0, exit);
        assertEquals("injected-value", readText(outFile));
    }

    @Test
    @DisplayName("discoverBuildUnits returns root Maven unit when root pom exists")
    void discoverBuildUnitsReturnsRootMavenUnitWhenRootPomExists() throws Exception {
        Files.writeString(projectDir.resolve("pom.xml"), "<project/>");
        Files.writeString(mkdir("service").resolve("pom.xml"), "<project/>");

        List<BuildUnit> units =
                ProcessRunner.discoverBuildUnits(projectDir, NoOpRunnerLogger.INSTANCE);

        assertEquals(Set.of(new UnitPath(BuildToolKind.MAVEN, "")), unitPaths(units));
    }

    @Test
    @DisplayName("discoverBuildUnits returns root Gradle unit when root settings exists")
    void discoverBuildUnitsReturnsRootGradleUnitWhenRootSettingsExists() throws Exception {
        Files.writeString(projectDir.resolve("settings.gradle.kts"), "include(\":app\")");
        Files.writeString(mkdir("app").resolve("build.gradle.kts"), "");

        List<BuildUnit> units =
                ProcessRunner.discoverBuildUnits(projectDir, NoOpRunnerLogger.INSTANCE);

        assertEquals(Set.of(new UnitPath(BuildToolKind.GRADLE, "")), unitPaths(units));
    }

    @Test
    @DisplayName("discoverBuildUnits finds top-most Maven subdir units when root has no pom")
    void discoverBuildUnitsFindsTopMostMavenSubdirUnitsWhenRootHasNoPom() throws Exception {
        Files.writeString(mkdir("services/api").resolve("pom.xml"), "<project/>");
        Files.writeString(mkdir("services/worker").resolve("pom.xml"), "<project/>");

        List<BuildUnit> units =
                ProcessRunner.discoverBuildUnits(projectDir, NoOpRunnerLogger.INSTANCE);

        assertEquals(
                Set.of(
                        new UnitPath(BuildToolKind.MAVEN, "services/api"),
                        new UnitPath(BuildToolKind.MAVEN, "services/worker")),
                unitPaths(units));
    }

    @Test
    @DisplayName("discoverBuildUnits finds mixed Maven and Gradle subdir units")
    void discoverBuildUnitsFindsMixedMavenAndGradleSubdirUnits() throws Exception {
        Files.writeString(mkdir("java-api").resolve("pom.xml"), "<project/>");
        Files.writeString(mkdir("kotlin-api").resolve("build.gradle.kts"), "");

        List<BuildUnit> units =
                ProcessRunner.discoverBuildUnits(projectDir, NoOpRunnerLogger.INSTANCE);

        assertEquals(
                Set.of(
                        new UnitPath(BuildToolKind.MAVEN, "java-api"),
                        new UnitPath(BuildToolKind.GRADLE, "kotlin-api")),
                unitPaths(units));
    }

    @Test
    @DisplayName("discoverBuildUnits prunes nested build files below a top-most unit")
    void discoverBuildUnitsPrunesNestedBuildFilesBelowATopMostUnit() throws Exception {
        Files.writeString(mkdir("platform").resolve("pom.xml"), "<project/>");
        Files.writeString(mkdir("platform/module").resolve("pom.xml"), "<project/>");

        List<BuildUnit> units =
                ProcessRunner.discoverBuildUnits(projectDir, NoOpRunnerLogger.INSTANCE);

        assertEquals(Set.of(new UnitPath(BuildToolKind.MAVEN, "platform")), unitPaths(units));
    }

    @Test
    @DisplayName("discoverBuildUnits skips excluded directories")
    void discoverBuildUnitsSkipsExcludedDirectories() throws Exception {
        Files.writeString(mkdir("target/generated").resolve("pom.xml"), "<project/>");
        Files.writeString(mkdir("node_modules/example").resolve("build.gradle"), "");
        Files.writeString(mkdir("src/service").resolve("pom.xml"), "<project/>");

        List<BuildUnit> units =
                ProcessRunner.discoverBuildUnits(projectDir, NoOpRunnerLogger.INSTANCE);

        assertEquals(Set.of(new UnitPath(BuildToolKind.MAVEN, "src/service")), unitPaths(units));
    }

    @Test
    @DisplayName("discoverBuildUnits includes descriptors at depth three")
    void discoverBuildUnitsIncludesDescriptorsAtDepthThree() throws Exception {
        Files.writeString(mkdir("one/two/three").resolve("pom.xml"), "<project/>");

        List<BuildUnit> units =
                ProcessRunner.discoverBuildUnits(projectDir, NoOpRunnerLogger.INSTANCE);

        assertEquals(Set.of(new UnitPath(BuildToolKind.MAVEN, "one/two/three")), unitPaths(units));
    }

    @Test
    @DisplayName("discoverBuildUnits excludes descriptors deeper than depth three")
    void discoverBuildUnitsExcludesDescriptorsDeeperThanDepthThree() throws Exception {
        Files.writeString(mkdir("one/two/three/four").resolve("pom.xml"), "<project/>");

        List<BuildUnit> units =
                ProcessRunner.discoverBuildUnits(projectDir, NoOpRunnerLogger.INSTANCE);

        assertTrue(units.isEmpty(), "Depth-four descriptors should not be discovered");
    }

    @Test
    @DisplayName("discoverBuildUnits caps units and warns when more units are present")
    void discoverBuildUnitsCapsUnitsAndWarnsWhenMoreUnitsArePresent() throws Exception {
        for (int index = 0; index < 27; index++) {
            Files.writeString(mkdir("service-" + index).resolve("pom.xml"), "<project/>");
        }
        CapturingLogger logger = new CapturingLogger();

        List<BuildUnit> units = ProcessRunner.discoverBuildUnits(projectDir, 25, logger);

        assertEquals(25, units.size());
        assertTrue(
                logger.warns.stream()
                        .anyMatch(it -> it.contains("25") && it.contains("build unit")),
                "Expected cap warning, got " + logger.warns);
    }

    @Test
    @DisplayName("discoverBuildUnits sorts candidates before applying cap")
    void discoverBuildUnitsSortsCandidatesBeforeApplyingCap() throws Exception {
        Files.writeString(mkdir("z-service").resolve("pom.xml"), "<project/>");
        Files.writeString(mkdir("a-service").resolve("pom.xml"), "<project/>");
        Files.writeString(mkdir("m-service").resolve("pom.xml"), "<project/>");

        List<BuildUnit> units =
                ProcessRunner.discoverBuildUnits(projectDir, 2, NoOpRunnerLogger.INSTANCE);

        assertEquals(
                List.of(
                        new UnitPath(BuildToolKind.MAVEN, "a-service"),
                        new UnitPath(BuildToolKind.MAVEN, "m-service")),
                orderedUnitPaths(units));
    }

    @Test
    @DisplayName("discoverBuildUnitResult reports truncated discovery")
    void discoverBuildUnitResultReportsTruncatedDiscovery() throws Exception {
        Files.writeString(mkdir("a-service").resolve("pom.xml"), "<project/>");
        Files.writeString(mkdir("b-service").resolve("pom.xml"), "<project/>");

        BuildUnitDiscoveryResult result =
                ProcessRunner.discoverBuildUnitResult(projectDir, 1, NoOpRunnerLogger.INSTANCE);

        assertEquals(1, result.units().size());
        assertTrue(result.truncated());
    }

    @Test
    @DisplayName("discoverBuildUnits returns empty list for empty directory")
    void discoverBuildUnitsReturnsEmptyListForEmptyDirectory() throws Exception {
        List<BuildUnit> units =
                ProcessRunner.discoverBuildUnits(projectDir, NoOpRunnerLogger.INSTANCE);

        assertTrue(units.isEmpty());
    }

    @Test
    @DisplayName("detectBuildTool returns Maven for a root pom")
    void detectBuildToolReturnsMavenForARootPom() throws Exception {
        Files.writeString(projectDir.resolve("pom.xml"), "<project/>");

        assertEquals(
                BuildToolKind.MAVEN,
                ProcessRunner.detectBuildTool(projectDir, NoOpRunnerLogger.INSTANCE));
    }

    @Test
    @DisplayName("detectBuildTool returns Gradle for a root build file")
    void detectBuildToolReturnsGradleForARootBuildFile() throws Exception {
        Files.writeString(projectDir.resolve("build.gradle.kts"), "");

        assertEquals(
                BuildToolKind.GRADLE,
                ProcessRunner.detectBuildTool(projectDir, NoOpRunnerLogger.INSTANCE));
    }

    @Test
    @DisplayName("detectBuildTool returns Gradle for settings only")
    void detectBuildToolReturnsGradleForSettingsOnly() throws Exception {
        Files.writeString(projectDir.resolve("settings.gradle"), "pluginManagement {}");

        assertEquals(
                BuildToolKind.GRADLE,
                ProcessRunner.detectBuildTool(projectDir, NoOpRunnerLogger.INSTANCE));
    }

    @Test
    @DisplayName("detectBuildTool returns Gradle and warns when Maven and Gradle are both present")
    void detectBuildToolReturnsGradleAndWarnsWhenMavenAndGradleAreBothPresent() throws Exception {
        Files.writeString(projectDir.resolve("pom.xml"), "<project/>");
        Files.writeString(projectDir.resolve("build.gradle.kts"), "");
        CapturingLogger logger = new CapturingLogger();

        BuildToolKind tool = ProcessRunner.detectBuildTool(projectDir, logger);

        assertEquals(BuildToolKind.GRADLE, tool);
        assertTrue(
                logger.warns.stream()
                        .anyMatch(it -> it.contains("Both Gradle and Maven build files")),
                "Expected both-build-files warning, got " + logger.warns);
    }

    @Test
    @DisplayName("detectBuildTool returns None when no root descriptor is present")
    void detectBuildToolReturnsNoneWhenNoRootDescriptorIsPresent() throws Exception {
        assertEquals(
                BuildToolKind.NONE,
                ProcessRunner.detectBuildTool(projectDir, NoOpRunnerLogger.INSTANCE));
    }

    @Test
    @DisplayName("resolveMavenCommand prefers Unix wrapper then Windows wrapper then mvn")
    void resolveMavenCommandPrefersUnixWrapperThenWindowsWrapperThenMvn() throws Exception {
        assertEquals("mvn", ProcessRunner.resolveMavenCommand(projectDir));

        Files.writeString(projectDir.resolve("mvnw.cmd"), "");
        assertEquals("mvnw.cmd", ProcessRunner.resolveMavenCommand(projectDir));

        Files.writeString(projectDir.resolve("mvnw"), "");
        assertEquals("./mvnw", ProcessRunner.resolveMavenCommand(projectDir));
    }

    @Test
    @DisplayName("resolveMavenCommand can reuse root wrapper for subdirectory unit")
    void resolveMavenCommandCanReuseRootWrapperForSubdirectoryUnit() throws Exception {
        Path moduleDir = mkdir("services/api");
        Files.writeString(projectDir.resolve("mvnw"), "");

        assertEquals(
                projectDir.resolve("mvnw").toAbsolutePath().toString(),
                ProcessRunner.resolveMavenCommand(moduleDir, projectDir));
    }

    @Test
    @DisplayName("resolveGradleCommand prefers Unix wrapper then Windows wrapper then gradle")
    void resolveGradleCommandPrefersUnixWrapperThenWindowsWrapperThenGradle() throws Exception {
        assertEquals("gradle", ProcessRunner.resolveGradleCommand(projectDir));

        Files.writeString(projectDir.resolve("gradlew.bat"), "");
        assertEquals("gradlew.bat", ProcessRunner.resolveGradleCommand(projectDir));

        Files.writeString(projectDir.resolve("gradlew"), "");
        assertEquals("./gradlew", ProcessRunner.resolveGradleCommand(projectDir));
    }

    @Test
    @DisplayName("resolveGradleCommand can reuse root wrapper for subdirectory unit")
    void resolveGradleCommandCanReuseRootWrapperForSubdirectoryUnit() throws Exception {
        Path moduleDir = mkdir("services/api");
        Files.writeString(projectDir.resolve("gradlew"), "");

        assertEquals(
                projectDir.resolve("gradlew").toAbsolutePath().toString(),
                ProcessRunner.resolveGradleCommand(moduleDir, projectDir));
    }

    private static String readText(Path path) throws IOException {
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    }

    private static boolean deleteRecursively(Path root) {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return true;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            boolean ok = true;
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    ok = false;
                }
            }
            return ok;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    // NOTE(java-port): replaces Kotlin's Pair<BuildToolKind, String>.
    private record UnitPath(BuildToolKind tool, String path) {}

    private static final class CapturingLogger implements RunnerLogger {
        final List<String> warns = new ArrayList<>();

        @Override
        public void lifecycle(String message) {
            NoOpRunnerLogger.INSTANCE.lifecycle(message);
        }

        @Override
        public void info(String message) {
            NoOpRunnerLogger.INSTANCE.info(message);
        }

        @Override
        public void debug(String message) {
            NoOpRunnerLogger.INSTANCE.debug(message);
        }

        @Override
        public void warn(String message) {
            warns.add(message);
        }

        @Override
        public void error(String message, @Nullable Throwable cause) {
            NoOpRunnerLogger.INSTANCE.error(message, cause);
        }
    }
}
