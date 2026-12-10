package io.github.skhokhlov.rewriterunner.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.Unchecked;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Runs the release-shaped CLI inside a real Docker cgroup. This lane is deliberately separate from
 * the offline integration suite: Docker and the Java 21 runtime image are prerequisites and an
 * unavailable prerequisite is a failure, not a skip.
 */
@Tag("container")
class ContainerForkedDistributionIntegrationTest extends BaseIntegrationTest {
    private Path root = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        root = Files.createTempDirectory("forked-container-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(root);
    }

    @Test
    @DisplayName(
            "2 GiB cgroup drives automatic worker heap sizing and respects an explicit override")
    void gibCgroupDrivesAutomaticWorkerHeapSizingAndRespectsAnExplicitOverride() throws Exception {
        String fatJarProperty = System.getProperty("rewriterunner.test.fatJar");
        if (fatJarProperty == null) {
            throw new IllegalArgumentException("testContainer must provide the built fat JAR");
        }
        Path fatJar = Path.of(fatJarProperty);
        assertTrue(Files.isRegularFile(fatJar), "Missing fat JAR at " + fatJar);

        ContainerRun automatic = runContainer(fatJar, root.resolve("automatic"));
        assertEquals(0, automatic.exitCode(), automatic.output());
        assertEquals("new\n", readText(automatic.projectDir().resolve("sample.txt")));
        String automaticWorker = automatic.worker();
        assertNotNull(automaticWorker, automatic.output());
        assertEquals("AUTOMATIC", stringField(automaticWorker, "jvmConfigurationSource"));
        long expectedAutomaticHeap = 1433L * MIB;
        long observedAutomaticHeap = numberField(automaticWorker, "observedMaximumHeapBytes");
        assertTrue(
                observedAutomaticHeap >= expectedAutomaticHeap - 4 * MIB
                        && observedAutomaticHeap <= expectedAutomaticHeap + 4 * MIB,
                "Expected a roughly 1.4 GiB worker heap under --memory=2g: " + automaticWorker);

        ContainerRun explicit =
                runContainer(
                        fatJar, root.resolve("explicit"), List.of("--executor-jvm-arg=-Xmx768m"));
        assertEquals(0, explicit.exitCode(), explicit.output());
        assertEquals("new\n", readText(explicit.projectDir().resolve("sample.txt")));
        String explicitWorker = explicit.worker();
        assertNotNull(explicitWorker, explicit.output());
        assertEquals("RUNNER", stringField(explicitWorker, "jvmConfigurationSource"));
        assertEquals(768L * MIB, numberField(explicitWorker, "observedMaximumHeapBytes"));
    }

    private static final long MIB = 1024L * 1024L;

    private static final Pattern LST_WORKER_OBJECT =
            Pattern.compile("(?s)\\{[^{}]*\"executor\"\\s*:\\s*\"LST_WORKER\"[^{}]*}");

    private record ContainerRun(
            Path projectDir, int exitCode, String output, @Nullable String worker) {}

    private static ContainerRun runContainer(Path fatJar, Path projectDir) throws Exception {
        return runContainer(fatJar, projectDir, List.of());
    }

    private static ContainerRun runContainer(Path fatJar, Path projectDir, List<String> extraArgs)
            throws Exception {
        Files.createDirectories(projectDir);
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

        List<String> command = new ArrayList<>();
        command.add("docker");
        command.add("run");
        command.add("--rm");
        command.add("--memory=2g");
        command.add("--memory-swap=2g");
        command.add("--user=" + projectOwner(projectDir));
        command.add("--mount");
        command.add("type=bind,src=" + projectDir.toAbsolutePath() + ",dst=/project");
        command.add("--mount");
        command.add(
                "type=bind,src="
                        + fatJar.toAbsolutePath()
                        + ",dst=/app/rewrite-runner-all.jar,readonly");
        command.add("eclipse-temurin:21-jre");
        command.add("java");
        command.add("-jar");
        command.add("/app/rewrite-runner-all.jar");
        command.add("--project-dir=/project");
        command.add("--active-recipe=com.example.ReplaceOld");
        command.add("--skip-plugin-run");
        command.add("--plain-text-masks=**/*.txt");
        command.add("--cache-dir=/project/.cache");
        command.add("--output=report");
        command.addAll(extraArgs);
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        StringBuilder output = new StringBuilder();
        Thread drain =
                new Thread(
                        () -> {
                            try (BufferedReader reader =
                                    new BufferedReader(
                                            new InputStreamReader(
                                                    process.getInputStream(),
                                                    StandardCharsets.UTF_8))) {
                                String line;
                                while ((line = reader.readLine()) != null) {
                                    output.append(line).append('\n');
                                }
                            } catch (IOException e) {
                                throw Unchecked.rethrow(e);
                            }
                        },
                        "rewrite-runner-container-output");
        drain.setDaemon(true);
        drain.start();
        boolean finished = process.waitFor(180, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
        }
        drain.join(1_000);
        assertTrue(finished, "Container run timed out:\n" + output);

        Path reportFile = projectDir.resolve("openrewrite-report.json");
        String worker = null;
        if (Files.isRegularFile(reportFile)) {
            Matcher matcher = LST_WORKER_OBJECT.matcher(readText(reportFile));
            worker = matcher.find() ? matcher.group() : null;
        }
        return new ContainerRun(projectDir, process.exitValue(), output.toString(), worker);
    }

    private static String projectOwner(Path projectDir) throws Exception {
        Object uid = Files.getAttribute(projectDir, "unix:uid");
        Object gid = Files.getAttribute(projectDir, "unix:gid");
        return uid + ":" + gid;
    }

    private static long numberField(String text, String name) {
        Matcher matcher = Pattern.compile("\\\"" + name + "\\\"\\s*:\\s*(\\d+)").matcher(text);
        if (!matcher.find()) {
            throw new IllegalStateException("Missing numeric " + name + " in " + text);
        }
        return Long.parseLong(matcher.group(1));
    }

    private static String stringField(String text, String name) {
        Matcher matcher =
                Pattern.compile("\\\"" + name + "\\\"\\s*:\\s*\\\"([^\\\"]+)\\\"").matcher(text);
        if (!matcher.find()) {
            throw new IllegalStateException("Missing string " + name + " in " + text);
        }
        return matcher.group(1);
    }
}
