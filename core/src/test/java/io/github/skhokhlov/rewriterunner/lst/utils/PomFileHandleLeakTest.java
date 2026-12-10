package io.github.skhokhlov.rewriterunner.lst.utils;

import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.NoOpRunnerLogger;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * Regression tests guarding against file-descriptor leaks when reading {@code pom.xml} via {@code
 * MavenXpp3Reader}. The reader does not close streams it is given, so each call site must wrap the
 * input stream in {@code .use { }}.
 *
 * <p>Strategy: count entries under {@code /proc/self/fd} (Linux) or {@code /dev/fd} (macOS) before
 * and after a tight loop. If a call site leaks one FD per invocation, the count grows by {@code
 * LOOP_COUNT}; with the fix it stays within a small constant.
 */
class PomFileHandleLeakTest {
    // Per-process FD directory. Null on platforms without one (e.g. Windows);
    // tests below short-circuit when null.
    private final @Nullable Path fdDir =
            List.of(Path.of("/proc/self/fd"), Path.of("/dev/fd")).stream()
                    .filter(it -> Files.exists(it))
                    .findFirst()
                    .orElse(null);

    private final String pomXml =
            """
            <project>
                <modelVersion>4.0.0</modelVersion>
                <groupId>com.example</groupId>
                <artifactId>leak-probe</artifactId>
                <version>1.0</version>
                <build>
                    <plugins>
                        <plugin>
                            <artifactId>maven-compiler-plugin</artifactId>
                            <configuration>
                                <release>17</release>
                            </configuration>
                        </plugin>
                        <plugin>
                            <artifactId>kotlin-maven-plugin</artifactId>
                            <configuration>
                                <jvmTarget>17</jvmTarget>
                            </configuration>
                        </plugin>
                    </plugins>
                </build>
            </project>\
            """;

    private int openFdCount() throws IOException {
        try (Stream<Path> entries = Files.list(Objects.requireNonNull(fdDir))) {
            return (int) entries.count();
        }
    }

    private Path projectDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("pomleak-");
        Files.writeString(projectDir.resolve("pom.xml"), pomXml);
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
    }

    // Allow some slack: GC, JIT, classloader caches, etc. may open a few FDs.
    private final int tolerance = 25;
    private final int loopCount = 200;

    @Test
    @DisplayName("StaticBuildFileParser.parseMavenDependencies does not leak file handles")
    void staticBuildFileParserParseMavenDependenciesDoesNotLeakFileHandles() throws Exception {
        if (fdDir == null) {
            return;
        }
        StaticBuildFileParser parser = new StaticBuildFileParser(NoOpRunnerLogger.INSTANCE);
        // Warm up so any one-shot caches are populated before measuring.
        for (int i = 0; i < 5; i++) {
            parser.parseMavenDependencies(projectDir);
        }

        int before = openFdCount();
        for (int i = 0; i < loopCount; i++) {
            parser.parseMavenDependencies(projectDir);
        }
        int after = openFdCount();

        assertTrue(
                after - before < tolerance,
                "Expected FD count to stay bounded; before=" + before + " after=" + after);
    }

    @Test
    @DisplayName("VersionDetector reads pom.xml without leaking file handles")
    void versionDetectorReadsPomXmlWithoutLeakingFileHandles() throws Exception {
        if (fdDir == null) {
            return;
        }
        VersionDetector detector = new VersionDetector(NoOpRunnerLogger.INSTANCE);
        Path sourceFile = projectDir.resolve("src/main/java/Demo.java");
        Files.createDirectories(sourceFile.getParent());
        Files.writeString(sourceFile, "class Demo {}");

        // Warm up.
        for (int i = 0; i < 5; i++) {
            detector.detectJavaVersionForFile(sourceFile, projectDir, new HashMap<>());
            detector.detectKotlinVersionForFile(sourceFile, projectDir, new HashMap<>());
        }

        int before = openFdCount();
        for (int i = 0; i < loopCount; i++) {
            // Fresh cache each time so the pom.xml is actually re-read.
            detector.detectJavaVersionForFile(sourceFile, projectDir, new HashMap<>());
            detector.detectKotlinVersionForFile(sourceFile, projectDir, new HashMap<>());
        }
        int after = openFdCount();

        assertTrue(
                after - before < tolerance,
                "Expected FD count to stay bounded; before=" + before + " after=" + after);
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
}
