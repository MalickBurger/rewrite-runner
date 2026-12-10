package io.github.skhokhlov.rewriterunner.lst;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import io.github.skhokhlov.rewriterunner.AetherContext;
import io.github.skhokhlov.rewriterunner.NoOpRunnerLogger;
import io.github.skhokhlov.rewriterunner.ParseFailure;
import io.github.skhokhlov.rewriterunner.config.ToolConfig;
import io.github.skhokhlov.rewriterunner.lst.utils.ClasspathResolutionResult;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;

/**
 * Unit tests for {@link LstBuilder#parseGradleVersionFromWrapper}.
 *
 * <p>The method is {@code internal} so it can be tested directly without building a full LstBuilder
 * pipeline or requiring a local Gradle distribution to be installed.
 */
class GradleVersionParsingTest {
    private Path projectDir = Path.of("");

    @BeforeEach
    void createProjectDir() throws Exception {
        projectDir = Files.createTempDirectory("gvpt-");
    }

    @AfterEach
    void deleteProjectDir() {
        deleteRecursively(projectDir);
    }

    private final ProjectBuildStage failingBuildTool =
            new ProjectBuildStage(NoOpRunnerLogger.INSTANCE) {
                @Override
                public @Nullable List<Path> extractClasspath(Path projectDir) {
                    return null;
                }
            };

    private LstBuilder lstBuilder() {
        DependencyResolutionStage noOpDepStage =
                new DependencyResolutionStage(
                        AetherContext.build(
                                projectDir.resolve("cache").resolve("repository"),
                                NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public @Nullable ClasspathResolutionResult resolve(
                            Path projectDir, List<ParseFailure> parseFailures) {
                        return null;
                    }
                };
        return new LstBuilder(
                NoOpRunnerLogger.INSTANCE,
                projectDir.resolve("cache"),
                new ToolConfig(NoOpRunnerLogger.INSTANCE),
                failingBuildTool,
                noOpDepStage);
    }

    private Path writeWrapperProps(String distributionUrl) throws Exception {
        Path wrapperDir = projectDir.resolve("gradle/wrapper");
        wrapperDir.toFile().mkdirs();
        Path props = wrapperDir.resolve("gradle-wrapper.properties");
        Files.writeString(props, "distributionUrl=" + distributionUrl + "\n");
        return props;
    }

    // ─── stable releases ──────────────────────────────────────────────────

    @Test
    @DisplayName("parses two-part stable version from -bin distribution")
    void parsesTwoPartStableVersionFromBinDistribution() throws Exception {
        Path props =
                writeWrapperProps("https://services.gradle.org/distributions/gradle-8.7-bin.zip");
        assertEquals("8.7", lstBuilder().parseGradleVersionFromWrapper(props));
    }

    @Test
    @DisplayName("parses two-part stable version from -all distribution")
    void parsesTwoPartStableVersionFromAllDistribution() throws Exception {
        Path props =
                writeWrapperProps("https://services.gradle.org/distributions/gradle-8.7-all.zip");
        assertEquals("8.7", lstBuilder().parseGradleVersionFromWrapper(props));
    }

    @Test
    @DisplayName("parses three-part stable version")
    void parsesThreePartStableVersion() throws Exception {
        Path props =
                writeWrapperProps("https://services.gradle.org/distributions/gradle-8.7.3-bin.zip");
        assertEquals("8.7.3", lstBuilder().parseGradleVersionFromWrapper(props));
    }

    // ─── pre-release builds ───────────────────────────────────────────────

    @Test
    @DisplayName("parses RC version from distributionUrl")
    void parsesRCVersionFromDistributionUrl() throws Exception {
        // Before the fix, gradle-9.0-rc-1-bin.zip was not matched by the regex
        // because "-rc-1" precedes "-bin" and the old pattern only expected
        // "-bin" or "-all" immediately after the version digits.
        Path props =
                writeWrapperProps(
                        "https://services.gradle.org/distributions/gradle-9.0-rc-1-bin.zip");
        assertEquals("9.0-rc-1", lstBuilder().parseGradleVersionFromWrapper(props));
    }

    @Test
    @DisplayName("parses milestone version from distributionUrl")
    void parsesMilestoneVersionFromDistributionUrl() throws Exception {
        Path props =
                writeWrapperProps(
                        "https://services.gradle.org/distributions/gradle-9.0-milestone-1-bin.zip");
        assertEquals("9.0-milestone-1", lstBuilder().parseGradleVersionFromWrapper(props));
    }

    @Test
    @DisplayName("parses RC version with three-part base from distributionUrl")
    void parsesRCVersionWithThreePartBaseFromDistributionUrl() throws Exception {
        Path props =
                writeWrapperProps(
                        "https://services.gradle.org/distributions/gradle-8.7.3-rc-2-bin.zip");
        assertEquals("8.7.3-rc-2", lstBuilder().parseGradleVersionFromWrapper(props));
    }

    // ─── edge cases ───────────────────────────────────────────────────────

    @Test
    @DisplayName("returns null when distributionUrl property is absent")
    void returnsNullWhenDistributionUrlPropertyIsAbsent() throws Exception {
        Path wrapperDir = projectDir.resolve("gradle/wrapper");
        wrapperDir.toFile().mkdirs();
        Path props = wrapperDir.resolve("gradle-wrapper.properties");
        Files.writeString(props, "# no distributionUrl here\n");
        assertNull(lstBuilder().parseGradleVersionFromWrapper(props));
    }

    @Test
    @DisplayName("returns null when distributionUrl does not contain a recognisable Gradle version")
    void returnsNullWhenDistributionUrlDoesNotContainARecognisableGradleVersion() throws Exception {
        Path props = writeWrapperProps("file:///local/custom-build.zip");
        assertNull(lstBuilder().parseGradleVersionFromWrapper(props));
    }

    @Test
    @DisplayName("returns null when wrapper properties file does not exist")
    void returnsNullWhenWrapperPropertiesFileDoesNotExist() throws Exception {
        Path missing = projectDir.resolve("gradle/wrapper/gradle-wrapper.properties");
        // file intentionally NOT created
        assertNull(lstBuilder().parseGradleVersionFromWrapper(missing));
    }

    /** Kotlin's {@code File.deleteRecursively()}: best effort, never throws. */
    private static boolean deleteRecursively(Path root) {
        if (!Files.exists(root)) {
            return true;
        }
        boolean[] ok = {true};
        try {
            Files.walkFileTree(
                    root,
                    new SimpleFileVisitor<>() {
                        @Override
                        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                            try {
                                Files.delete(file);
                            } catch (IOException e) {
                                ok[0] = false;
                            }
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFileFailed(Path file, IOException exc) {
                            ok[0] = false;
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult postVisitDirectory(
                                Path dir, @Nullable IOException exc) {
                            try {
                                Files.delete(dir);
                            } catch (IOException e) {
                                ok[0] = false;
                            }
                            return FileVisitResult.CONTINUE;
                        }
                    });
        } catch (IOException e) {
            return false;
        }
        return ok[0];
    }
}
