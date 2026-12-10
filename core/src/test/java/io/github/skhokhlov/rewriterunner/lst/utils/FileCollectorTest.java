package io.github.skhokhlov.rewriterunner.lst.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

class FileCollectorTest {
    private Path projectDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("fcollector-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
    }

    private final FileCollector collector = new FileCollector();

    // ─── collectFiles — extension matching ────────────────────────────────────

    @Test
    @DisplayName("only files with matching extensions are collected")
    void onlyFilesWithMatchingExtensionsAreCollected() throws Exception {
        Files.writeString(projectDir.resolve("Hello.java"), "class Hello {}");
        Files.writeString(projectDir.resolve("config.yaml"), "key: value");
        Files.writeString(projectDir.resolve("data.json"), "{}");

        Map<String, List<Path>> result =
                collector.collectFiles(projectDir, Set.of(".java"), List.of());

        assertEquals(Set.of(".java"), result.keySet());
        assertEquals(1, sizeOf(result, ".java"));
    }

    @Test
    @DisplayName("multiple extensions are collected into separate buckets")
    void multipleExtensionsAreCollectedIntoSeparateBuckets() throws Exception {
        Files.writeString(projectDir.resolve("Hello.java"), "class Hello {}");
        Files.writeString(projectDir.resolve("config.yaml"), "key: value");

        Map<String, List<Path>> result =
                collector.collectFiles(projectDir, Set.of(".java", ".yaml"), List.of());

        assertEquals(1, sizeOf(result, ".java"));
        assertEquals(1, sizeOf(result, ".yaml"));
    }

    // ─── collectFiles — Dockerfile name-based detection ──────────────────────

    @Test
    @DisplayName("Dockerfile without extension is bucketed under .dockerfile")
    void dockerfileWithoutExtensionIsBucketedUnderDockerfile() throws Exception {
        Files.writeString(projectDir.resolve("Dockerfile"), "FROM ubuntu:22.04");

        Map<String, List<Path>> result =
                collector.collectFiles(projectDir, Set.of(".dockerfile"), List.of());

        assertEquals(1, sizeOf(result, ".dockerfile"));
        assertEquals("Dockerfile", first(getValue(result, ".dockerfile")).getFileName().toString());
    }

    @Test
    @DisplayName("Dockerfile.dev is picked up by name prefix")
    void dockerfileDevIsPickedUpByNamePrefix() throws Exception {
        Files.writeString(projectDir.resolve("Dockerfile.dev"), "FROM ubuntu:22.04");

        Map<String, List<Path>> result =
                collector.collectFiles(projectDir, Set.of(".dockerfile"), List.of());

        assertEquals(1, sizeOf(result, ".dockerfile"));
    }

    @Test
    @DisplayName("Containerfile without extension is bucketed under .dockerfile")
    void containerfileWithoutExtensionIsBucketedUnderDockerfile() throws Exception {
        Files.writeString(projectDir.resolve("Containerfile"), "FROM fedora:latest");

        Map<String, List<Path>> result =
                collector.collectFiles(projectDir, Set.of(".dockerfile"), List.of());

        assertEquals(1, sizeOf(result, ".dockerfile"));
    }

    @Test
    @DisplayName("Dockerfile is NOT collected when .dockerfile is not in effective set")
    void dockerfileIsNotCollectedWhenDockerfileIsNotInEffectiveSet() throws Exception {
        Files.writeString(projectDir.resolve("Dockerfile"), "FROM ubuntu:22.04");
        Files.writeString(projectDir.resolve("app.properties"), "key=value");

        Map<String, List<Path>> result =
                collector.collectFiles(projectDir, Set.of(".properties"), List.of());

        assertTrue(isNullOrEmpty(result.get(".dockerfile")));
    }

    // ─── collectFiles — excluded directories ──────────────────────────────────

    @Test
    @DisplayName("files inside build/ are excluded")
    void filesInsideBuildAreExcluded() throws Exception {
        Files.writeString(projectDir.resolve("Hello.java"), "class Hello {}");
        Files.createDirectories(projectDir.resolve("build"));
        Files.writeString(projectDir.resolve("build/Generated.java"), "class Generated {}");

        Map<String, List<Path>> result =
                collector.collectFiles(projectDir, Set.of(".java"), List.of());

        assertEquals(1, sizeOf(result, ".java"));
        assertEquals("Hello.java", first(getValue(result, ".java")).getFileName().toString());
    }

    @Test
    @DisplayName("files inside target/ are excluded")
    void filesInsideTargetAreExcluded() throws Exception {
        Files.writeString(projectDir.resolve("Hello.java"), "class Hello {}");
        Files.createDirectories(projectDir.resolve("target"));
        Files.writeString(projectDir.resolve("target/Compiled.java"), "class Compiled {}");

        Map<String, List<Path>> result =
                collector.collectFiles(projectDir, Set.of(".java"), List.of());

        assertEquals(1, sizeOf(result, ".java"));
    }

    @Test
    @DisplayName("files inside node_modules/ are excluded")
    void filesInsideNodeModulesAreExcluded() throws Exception {
        Files.createDirectories(projectDir.resolve("node_modules"));
        Files.writeString(projectDir.resolve("node_modules/package.json"), "{}");

        Map<String, List<Path>> result =
                collector.collectFiles(projectDir, Set.of(".json"), List.of());

        assertTrue(isNullOrEmpty(result.get(".json")));
    }

    @Test
    @DisplayName("files inside .git/ are excluded")
    void filesInsideGitAreExcluded() throws Exception {
        Files.createDirectories(projectDir.resolve(".git"));
        Files.writeString(projectDir.resolve(".git/COMMIT_EDITMSG"), "initial commit");
        Files.writeString(projectDir.resolve("app.properties"), "key=value");

        Map<String, List<Path>> result =
                collector.collectFiles(projectDir, Set.of(".properties"), List.of());

        assertEquals(1, sizeOf(result, ".properties"));
    }

    // ─── collectFiles — glob excludePaths ─────────────────────────────────────

    @Test
    @DisplayName("glob excludePaths patterns exclude matching files")
    void globExcludePathsPatternsExcludeMatchingFiles() throws Exception {
        Files.createDirectories(projectDir.resolve("src"));
        Files.writeString(projectDir.resolve("src/Main.java"), "class Main {}");
        Files.createDirectories(projectDir.resolve("generated"));
        Files.writeString(projectDir.resolve("generated/Gen.java"), "class Gen {}");

        Map<String, List<Path>> result =
                collector.collectFiles(projectDir, Set.of(".java"), List.of("generated/**"));

        assertEquals(1, sizeOf(result, ".java"));
        assertEquals("Main.java", first(getValue(result, ".java")).getFileName().toString());
    }

    @Test
    @DisplayName("multiple glob patterns can be applied")
    void multipleGlobPatternsCanBeApplied() throws Exception {
        Files.createDirectories(projectDir.resolve("src/main"));
        Files.writeString(projectDir.resolve("src/main/Main.java"), "class Main {}");
        Files.createDirectories(projectDir.resolve("generated"));
        Files.writeString(projectDir.resolve("generated/Gen.java"), "class Gen {}");
        Files.createDirectories(projectDir.resolve("vendor"));
        Files.writeString(projectDir.resolve("vendor/Lib.java"), "class Lib {}");

        Map<String, List<Path>> result =
                collector.collectFiles(
                        projectDir, Set.of(".java"), List.of("generated/**", "vendor/**"));

        assertEquals(1, sizeOf(result, ".java"));
    }

    @Test
    @DisplayName("excludePaths double-star glob keeps original root-level matching behavior")
    void excludePathsDoubleStarGlobKeepsOriginalRootLevelMatchingBehavior() throws Exception {
        Files.writeString(projectDir.resolve("README.md"), "# root");
        Files.createDirectories(projectDir.resolve("docs"));
        Files.writeString(projectDir.resolve("docs/README.md"), "# nested");

        Map<String, List<Path>> result =
                collector.collectFiles(
                        projectDir, Set.of(".java"), List.of("**/*.md"), List.of("**/*.md"));

        assertEquals(
                List.of("README.md"),
                getValue(result, FileCollector.PLAIN_TEXT).stream()
                        .map(it -> it.getFileName().toString())
                        .toList());
    }

    // ─── collectFiles — plain-text masks ─────────────────────────────────────

    @Test
    @DisplayName("plain text masks collect extensionless and text files into plain-text bucket")
    void plainTextMasksCollectExtensionlessAndTextFilesIntoPlainTextBucket() throws Exception {
        Files.writeString(projectDir.resolve("CODEOWNERS"), "* @team");
        Files.writeString(projectDir.resolve("Makefile"), "all:\n\techo ok");
        Files.writeString(projectDir.resolve("foo.md"), "# notes");
        Files.writeString(projectDir.resolve("bar.sh"), "echo ok");

        Map<String, List<Path>> result =
                collector.collectFiles(
                        projectDir,
                        Set.of(".java"),
                        List.of(),
                        List.of("**/CODEOWNERS", "**/[mM]akefile", "**/*.md", "**/*.sh"));

        Set<String> plainTextNames =
                getValue(result, FileCollector.PLAIN_TEXT).stream()
                        .map(it -> it.getFileName().toString())
                        .collect(Collectors.toCollection(LinkedHashSet::new));
        assertEquals(Set.of("CODEOWNERS", "Makefile", "foo.md", "bar.sh"), plainTextNames);
    }

    @Test
    @DisplayName("specialized parsers win over plain text masks")
    void specializedParsersWinOverPlainTextMasks() throws Exception {
        Files.writeString(projectDir.resolve("Dockerfile"), "FROM ubuntu:22.04");
        Files.writeString(projectDir.resolve("Dockerfile.dev"), "FROM ubuntu:22.04");
        Files.writeString(projectDir.resolve("template.qute.java"), "class Template {}");

        Map<String, List<Path>> result =
                collector.collectFiles(
                        projectDir,
                        Set.of(".java", ".dockerfile"),
                        List.of(),
                        List.of("**/Dockerfile*", "**/*.qute.java"));

        assertEquals(
                Set.of("Dockerfile", "Dockerfile.dev"),
                getValue(result, ".dockerfile").stream()
                        .map(it -> it.getFileName().toString())
                        .collect(Collectors.toCollection(LinkedHashSet::new)));
        assertEquals(
                List.of("template.qute.java"),
                getValue(result, ".java").stream().map(it -> it.getFileName().toString()).toList());
        assertTrue(isNullOrEmpty(result.get(FileCollector.PLAIN_TEXT)));
    }

    @Test
    @DisplayName("excludePaths wins over plain text masks")
    void excludePathsWinsOverPlainTextMasks() throws Exception {
        Files.writeString(projectDir.resolve("README.md"), "# include");
        Files.createDirectories(projectDir.resolve("generated"));
        Files.writeString(projectDir.resolve("generated/README.md"), "# generated");

        Map<String, List<Path>> result =
                collector.collectFiles(
                        projectDir, Set.of(".java"), List.of("generated/**"), List.of("**/*.md"));

        assertEquals(
                List.of("README.md"),
                getValue(result, FileCollector.PLAIN_TEXT).stream()
                        .map(it -> it.getFileName().toString())
                        .toList());
    }

    @Test
    @DisplayName("plain text mask skips files larger than size threshold")
    void plainTextMaskSkipsFilesLargerThanSizeThreshold() throws Exception {
        Path small = projectDir.resolve("small.txt");
        Path large = projectDir.resolve("large.txt");
        Files.writeString(small, "small");
        try (OutputStream out = Files.newOutputStream(large)) {
            out.write(new byte[(FileCollector.PLAIN_TEXT_SIZE_THRESHOLD_MB * 1024 * 1024) + 1]);
        }

        Map<String, List<Path>> result =
                collector.collectFiles(projectDir, Set.of(".java"), List.of(), List.of("**/*.txt"));

        Set<String> names =
                getValue(result, FileCollector.PLAIN_TEXT).stream()
                        .map(it -> it.getFileName().toString())
                        .collect(Collectors.toCollection(LinkedHashSet::new));
        assertEquals(Set.of("small.txt"), names);
        assertFalse(names.contains("large.txt"));
    }

    private static @Nullable Integer sizeOf(Map<String, List<Path>> result, String key) {
        List<Path> bucket = result.get(key);
        return bucket != null ? bucket.size() : null;
    }

    private static List<Path> getValue(Map<String, List<Path>> result, String key) {
        List<Path> bucket = result.get(key);
        if (bucket == null) {
            throw new NoSuchElementException("Key " + key + " is missing in the map.");
        }
        return bucket;
    }

    private static Path first(List<Path> list) {
        if (list.isEmpty()) {
            throw new NoSuchElementException("List is empty.");
        }
        return list.get(0);
    }

    private static boolean isNullOrEmpty(@Nullable List<Path> list) {
        return list == null || list.isEmpty();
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
