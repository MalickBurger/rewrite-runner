package io.github.skhokhlov.rewriterunner.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Exercises the release-shaped fat JAR rather than an in-process Picocli helper. */
@Tag("worker")
class ForkedDistributionIntegrationTest extends BaseIntegrationTest {
    private static final Pattern LST_WORKER_OBJECT =
            Pattern.compile("(?s)\\{[^{}]*\"executor\"\\s*:\\s*\"LST_WORKER\"[^{}]*}");

    private Path projectDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("forked-distribution-project-");
        Files.writeString(
                projectDir.resolve("rewrite.yaml"),
                """
                ---
                type: specs.openrewrite.org/v1beta/recipe
                name: com.example.ReplaceOld
                recipeList:
                  - org.openrewrite.text.FindAndReplace:
                      find: old
                      replace: new
                      regex: false
                      filePattern: "**/*.txt"
                      plaintextOnly: true\
                """);
        Files.writeString(projectDir.resolve("sample.txt"), "old\n");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
    }

    @Test
    @DisplayName("relative fat JAR starts the default worker in a different project directory")
    void relativeFatJarStartsTheDefaultWorkerInADifferentProjectDirectory() throws Exception {
        Path launchDir = Files.createTempDirectory("forked-distribution-launch with spaces-");
        try {
            Path relativeJar = Path.of("lib with spaces", "runner with spaces.jar");
            Path jar = launchDir.resolve(relativeJar);
            Files.createDirectories(jar.getParent());
            Files.copy(Path.of(System.getProperty("rewriterunner.test.fatJar")), jar);
            Path java =
                    Path.of(
                            System.getProperty("java.home"),
                            "bin",
                            isWindowsName() ? "java.exe" : "java");
            Path log = launchDir.resolve("cli.log");
            Process process =
                    new ProcessBuilder(
                                    java.toString(),
                                    "-jar",
                                    relativeJar.toString(),
                                    "--project-dir=" + projectDir,
                                    "--active-recipe=com.example.ReplaceOld",
                                    "--skip-plugin-run",
                                    "--no-maven-central",
                                    "--cache-dir=" + projectDir.resolve("cache"),
                                    "--plain-text-masks=**/*.txt",
                                    "--lst-worker-jvm-arg=-Xmx128m",
                                    "--lst-worker-timeout=30s",
                                    "--output=report")
                            .directory(launchDir.toFile())
                            .redirectErrorStream(true)
                            .redirectOutput(log.toFile())
                            .start();
            try {
                assertTrue(process.waitFor(60, TimeUnit.SECONDS), "CLI timed out");
                assertEquals(0, process.exitValue(), readText(log));
                assertEquals("new\n", readText(projectDir.resolve("sample.txt")));
                String report = readText(projectDir.resolve("openrewrite-report.json"));
                String worker = findWorker(report);
                assertNotNull(worker, report);
                long workerPid = numberField(worker, "processId");
                assertTrue(workerPid > 0);
                assertTrue(workerPid != process.pid());
                assertFalse(ProcessHandle.of(workerPid).map(it -> it.isAlive()).orElse(false));
            } finally {
                if (process.isAlive()) {
                    process.descendants().forEach(it -> it.destroyForcibly());
                    process.destroyForcibly();
                    process.waitFor(5, TimeUnit.SECONDS);
                }
            }
        } finally {
            deleteRecursively(launchDir);
        }
    }

    @Test
    @DisplayName("fat JAR reports a corrupt cached recipe through the forked worker")
    void fatJarReportsACorruptCachedRecipeThroughTheForkedWorker() throws Exception {
        Path cache = projectDir.resolve("cache");
        Path artifactDir =
                Files.createDirectories(cache.resolve("repository/com/example/recipes/1.0"));
        Files.writeString(
                artifactDir.resolve("recipes-1.0.pom"),
                """
                <project><modelVersion>4.0.0</modelVersion>
                <groupId>com.example</groupId><artifactId>recipes</artifactId>
                <version>1.0</version></project>\
                """);
        Path jar = artifactDir.resolve("recipes-1.0.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new JarEntry("META-INF/rewrite/recipes.yml"));
            out.write(
                    readText(projectDir.resolve("rewrite.yaml")).getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        Files.delete(projectDir.resolve("rewrite.yaml"));
        String javaName = isWindowsName() ? "java.exe" : "java";
        Path java = Path.of(System.getProperty("java.home"), "bin", javaName);
        Path fatJar = Path.of(System.getProperty("rewriterunner.test.fatJar"));

        ExitAndOutput good = runCli(java, fatJar, cache, "good.log");
        assertEquals(0, good.exit(), good.output());
        assertTrue(good.output().contains("+new"), good.output());
        Files.write(jar, Arrays.copyOf(Files.readAllBytes(jar), 64));
        ExitAndOutput bad = runCli(java, fatJar, cache, "bad.log");
        assertTrue(bad.exit() != 0, bad.output());
        assertTrue(bad.output().contains("Recipe classpath entry is unusable"), bad.output());
        assertTrue(bad.output().contains("recipes-1.0.jar"), bad.output());
        assertFalse(
                bad.output().contains("Recipe 'com.example.ReplaceOld' not found"), bad.output());
        assertEquals("old\n", readText(projectDir.resolve("sample.txt")));
    }

    /** The Kotlin test's local {@code runCli(logName)} helper; returns the former {@code Pair}. */
    private ExitAndOutput runCli(Path java, Path fatJar, Path cache, String logName)
            throws Exception {
        Path log = projectDir.resolve(logName);
        Process process =
                new ProcessBuilder(
                                java.toString(),
                                "-jar",
                                fatJar.toString(),
                                "--project-dir=" + projectDir,
                                "--active-recipe=com.example.ReplaceOld",
                                "--recipe-artifact=com.example:recipes:1.0",
                                "--cache-dir=" + cache,
                                "--no-maven-central",
                                "--skip-plugin-run",
                                "--execution-mode=forked",
                                "--lst-worker-timeout=30s",
                                "--dry-run",
                                "--plain-text-masks=**/*.txt")
                        .redirectErrorStream(true)
                        .redirectOutput(log.toFile())
                        .start();
        try {
            assertTrue(process.waitFor(60, TimeUnit.SECONDS), "CLI timed out");
            return new ExitAndOutput(process.exitValue(), readText(log));
        } finally {
            if (process.isAlive()) {
                process.descendants().forEach(it -> it.destroyForcibly());
                process.destroyForcibly();
                process.waitFor(5, TimeUnit.SECONDS);
            }
        }
    }

    private record ExitAndOutput(int exit, String output) {}

    @Test
    @DisplayName("fat JAR starts a separate worker and reports its observed heap")
    void fatJarStartsASeparateWorkerAndReportsItsObservedHeap() throws Exception {
        Path fatJar = Path.of(System.getProperty("rewriterunner.test.fatJar"));
        assertTrue(Files.isRegularFile(fatJar), "Missing fat JAR at " + fatJar);
        Path java =
                Path.of(
                        System.getProperty("java.home"),
                        "bin",
                        isWindowsName() ? "java.exe" : "java");
        Process process =
                new ProcessBuilder(
                                java.toString(),
                                "-jar",
                                fatJar.toString(),
                                "--project-dir=" + projectDir,
                                "--active-recipe=com.example.ReplaceOld",
                                "--skip-plugin-run",
                                "--plain-text-masks=**/*.txt",
                                "--lst-worker-jvm-arg=-Xmx128m",
                                "--output=report")
                        .redirectErrorStream(true)
                        .start();
        boolean completed = process.waitFor(90, TimeUnit.SECONDS);
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);

        assertTrue(completed, "fat JAR did not complete: " + output);
        assertEquals(0, process.exitValue(), output);
        assertEquals("new\n", readText(projectDir.resolve("sample.txt")));

        String report = readText(projectDir.resolve("openrewrite-report.json"));
        String worker = findWorker(report);
        assertNotNull(worker, report);
        long workerPid = numberField(worker, "processId");
        assertTrue(workerPid > 0);
        assertTrue(workerPid != ProcessHandle.current().pid());
        assertEquals(128L * 1024L * 1024L, numberField(worker, "observedMaximumHeapBytes"));
        assertFalse(ProcessHandle.of(workerPid).map(it -> it.isAlive()).orElse(false));
    }

    /** {@code System.getProperty("os.name").contains("win", ignoreCase = true)}. */
    private static boolean isWindowsName() {
        return System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");
    }

    private static @Nullable String findWorker(String report) {
        Matcher matcher = LST_WORKER_OBJECT.matcher(report);
        return matcher.find() ? matcher.group() : null;
    }

    private static long numberField(String jsonObject, String name) {
        Matcher matcher = Pattern.compile("\"" + name + "\"\\s*:\\s*(\\d+)").matcher(jsonObject);
        if (!matcher.find()) {
            throw new IllegalStateException("Missing numeric " + name + " in " + jsonObject);
        }
        return Long.parseLong(matcher.group(1));
    }
}
