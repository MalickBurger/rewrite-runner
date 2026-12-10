package io.github.skhokhlov.rewriterunner.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.ExecutionMode;
import io.github.skhokhlov.rewriterunner.ExecutorOutcome;
import io.github.skhokhlov.rewriterunner.NoOpRunnerLogger;
import io.github.skhokhlov.rewriterunner.RewriteRunner;
import io.github.skhokhlov.rewriterunner.RunResult;
import io.github.skhokhlov.rewriterunner.RunnerLogger;
import io.github.skhokhlov.rewriterunner.Unchecked;
import io.github.skhokhlov.rewriterunner.WorkerCommand;
import io.github.skhokhlov.rewriterunner.WorkerCommandFactory;
import io.github.skhokhlov.rewriterunner.WorkerCommandRequest;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.regex.Pattern;

/** Exercises actual child JVM lifecycle and framing failures through the public builder seam. */
@Tag("worker")
class ForkedWorkerProtocolLifecycleTest {
    private Path projectDir = Path.of("");
    private Path cacheDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("worker-protocol-project-");
        cacheDir = Files.createTempDirectory("worker-protocol-cache-");
        Files.writeString(projectDir.resolve("sample.txt"), "unchanged\n");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
        deleteRecursively(cacheDir);
    }

    @Test
    @DisplayName(
            "a custom launcher receives absolute mixed JAR and relative class-directory entries")
    void aCustomLauncherReceivesAbsoluteMixedJarAndRelativeClassDirectoryEntries()
            throws Exception {
        Path launchDir =
                Files.createTempDirectory(
                        Path.of("").toAbsolutePath(), "worker launch with spaces-");
        try {
            List<String> classpathEntries = new ArrayList<>();
            for (String entry :
                    System.getProperty("java.class.path")
                            .split(Pattern.quote(String.valueOf(File.pathSeparatorChar)), -1)) {
                Path path = Path.of(entry).toAbsolutePath();
                if (Files.isDirectory(path)) {
                    classpathEntries.add(launchDir.relativize(path).toString());
                } else {
                    // Valid redundant separators prove absolute entries retain their spelling.
                    classpathEntries.add(
                            entry.replace(File.separator, File.separator + File.separator));
                }
            }
            String classpath = String.join(File.pathSeparator, classpathEntries);
            Path java =
                    Path.of(
                            System.getProperty("java.home"),
                            "bin",
                            System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win")
                                    ? "java.exe"
                                    : "java");
            Path log = launchDir.resolve("coordinator.log");
            Process process =
                    new ProcessBuilder(
                                    java.toString(),
                                    "-cp",
                                    classpath,
                                    ForkedWorkerFixture.class.getName(),
                                    "relative-coordinator",
                                    projectDir.toString(),
                                    cacheDir.toString())
                            .directory(launchDir.toFile())
                            .redirectErrorStream(true)
                            .redirectOutput(log.toFile())
                            .start();
            try {
                assertTrue(process.waitFor(30, TimeUnit.SECONDS), "Coordinator timed out");
                assertEquals(0, process.exitValue(), Files.readString(log));
                assertEquals("unchanged\n", Files.readString(projectDir.resolve("sample.txt")));
            } finally {
                if (process.isAlive()) {
                    process.descendants().forEach(ProcessHandle::destroyForcibly);
                    process.destroyForcibly();
                    process.waitFor(5, TimeUnit.SECONDS);
                }
            }
        } finally {
            deleteRecursively(launchDir);
        }
    }

    @Test
    @DisplayName("an incompatible worker handshake is terminal and never retries work in process")
    void anIncompatibleWorkerHandshakeIsTerminalAndNeverRetriesWorkInProcess() throws Exception {
        AtomicReference<@Nullable Path> requestDirectory = new AtomicReference<>();
        ForkedWorkerException failure =
                assertThrows(
                        ForkedWorkerException.class,
                        () ->
                                runner(
                                                projectDir,
                                                cacheDir,
                                                fixtureCommand("incompatible", requestDirectory))
                                        .run());

        assertEquals(ExecutorOutcome.PROTOCOL_FAILURE, failure.getAttempt().outcome());
        assertEquals("unchanged\n", Files.readString(projectDir.resolve("sample.txt")));
        assertFalse(Files.exists(notNull(requestDirectory.get())));
    }

    @Test
    @DisplayName(
            "worker timeout terminates its complete Java process tree and cleans transport files")
    void workerTimeoutTerminatesItsCompleteJavaProcessTreeAndCleansTransportFiles()
            throws Exception {
        Path pids = Files.createTempFile("worker-protocol-pids-", ".txt");
        AtomicReference<@Nullable Path> requestDirectory = new AtomicReference<>();
        try {
            ForkedWorkerException failure =
                    assertThrows(
                            ForkedWorkerException.class,
                            () ->
                                    runner(
                                                    projectDir,
                                                    cacheDir,
                                                    fixtureCommand(
                                                            "tree",
                                                            requestDirectory,
                                                            request -> List.of(pids.toString())),
                                                    Duration.ofMillis(750),
                                                    List.of(),
                                                    NoOpRunnerLogger.INSTANCE)
                                            .run());

            assertEquals(ExecutorOutcome.TIMEOUT, failure.getAttempt().outcome());
            List<Long> recordedPids = waitForPids(pids);
            assertTrue(recordedPids.size() >= 2, "Fixture did not record parent and child PIDs");
            assertTrue(
                    awaitCondition(() ->
                            recordedPids.stream()
                                    .noneMatch(ForkedWorkerProtocolLifecycleTest::isAlive)),
                    "Timed-out worker descendants remained alive: " + recordedPids);
            assertFalse(Files.exists(notNull(requestDirectory.get())));
        } finally {
            Files.deleteIfExists(pids);
        }
    }

    @Test
    @DisplayName("a relative cache directory is made absolute before it is sent to the worker")
    void aRelativeCacheDirectoryIsMadeAbsoluteBeforeItIsSentToTheWorker() {
        Path relativeCacheDir = Path.of("forked-worker-cache-" + UUID.randomUUID());
        AtomicReference<String> serializedCacheDir = new AtomicReference<>();
        WorkerCommandFactory command =
                request -> {
                    WorkerRequestEnvelope envelope;
                    try {
                        envelope =
                                WorkerJson.read(
                                        Files.readString(request.requestFile()),
                                        WorkerRequestEnvelope.class);
                    } catch (IOException e) {
                        throw Unchecked.rethrow(e);
                    }
                    serializedCacheDir.set(envelope.request().cacheDir());
                    return fixtureCommand("incompatible", new AtomicReference<>()).create(request);
                };

        assertThrows(
                ForkedWorkerException.class,
                () -> runner(projectDir, relativeCacheDir, command).run());

        assertEquals(
                relativeCacheDir.toAbsolutePath().normalize().toString(), serializedCacheDir.get());
    }

    @Test
    @DisplayName("a partial worker response is a terminal protocol failure")
    void aPartialWorkerResponseIsATerminalProtocolFailure() throws Exception {
        AtomicReference<@Nullable Path> requestDirectory = new AtomicReference<>();
        ForkedWorkerException failure =
                assertThrows(
                        ForkedWorkerException.class,
                        () ->
                                runner(
                                                projectDir,
                                                cacheDir,
                                                fixtureCommand(
                                                        "partial-response",
                                                        requestDirectory,
                                                        request ->
                                                                List.of(
                                                                        request.responseFile()
                                                                                .toString())))
                                        .run());

        assertEquals(ExecutorOutcome.PROTOCOL_FAILURE, failure.getAttempt().outcome());
        assertEquals("unchanged\n", Files.readString(projectDir.resolve("sample.txt")));
        assertFalse(Files.exists(notNull(requestDirectory.get())));
    }

    @Test
    @DisplayName("a missing worker response is a terminal protocol failure")
    void aMissingWorkerResponseIsATerminalProtocolFailure() throws Exception {
        AtomicReference<@Nullable Path> requestDirectory = new AtomicReference<>();
        ForkedWorkerException failure =
                assertThrows(
                        ForkedWorkerException.class,
                        () ->
                                runner(
                                                projectDir,
                                                cacheDir,
                                                fixtureCommand(
                                                        "missing-response", requestDirectory))
                                        .run());

        assertEquals(ExecutorOutcome.PROTOCOL_FAILURE, failure.getAttempt().outcome());
        assertEquals("unchanged\n", Files.readString(projectDir.resolve("sample.txt")));
        assertFalse(Files.exists(notNull(requestDirectory.get())));
    }

    @Test
    @DisplayName("incidental worker stdout and stderr remain debug output around framed events")
    void incidentalWorkerStdoutAndStderrRemainDebugOutputAroundFramedEvents() {
        AtomicReference<@Nullable Path> requestDirectory = new AtomicReference<>();
        CapturingWorkerLogger logger = new CapturingWorkerLogger();

        RunResult result =
                runner(
                                projectDir,
                                cacheDir,
                                fixtureCommand(
                                        "incidental-output",
                                        requestDirectory,
                                        request ->
                                                List.of(
                                                        request.requestFile().toString(),
                                                        request.responseFile().toString())),
                                null,
                                List.of(),
                                logger)
                        .run();

        assertEquals(
                ExecutorOutcome.NO_CHANGES,
                single(result.executionDiagnostics().executorAttempts()).outcome());
        assertTrue(
                logger.debugMessages.stream().anyMatch(it -> it.contains("before framed event")));
        assertTrue(logger.debugMessages.stream().anyMatch(it -> it.contains("after framed event")));
        assertTrue(logger.debugMessages.stream().anyMatch(it -> it.contains("incidental stderr")));
        assertFalse(Files.exists(notNull(requestDirectory.get())));
    }

    @Test
    @DisplayName("a real worker heap exhaustion is confirmed from its JVM output")
    void aRealWorkerHeapExhaustionIsConfirmedFromItsJvmOutput() throws Exception {
        AtomicReference<@Nullable Path> requestDirectory = new AtomicReference<>();
        ForkedWorkerException failure =
                assertThrows(
                        ForkedWorkerException.class,
                        () ->
                                runner(
                                                projectDir,
                                                cacheDir,
                                                fixtureCommand("oom", requestDirectory),
                                                Duration.ofSeconds(10),
                                                List.of("-Xmx32m"),
                                                NoOpRunnerLogger.INSTANCE)
                                        .run());

        assertEquals(ExecutorOutcome.CONFIRMED_HEAP_OOM, failure.getAttempt().outcome());
        assertEquals("unchanged\n", Files.readString(projectDir.resolve("sample.txt")));
        assertFalse(Files.exists(notNull(requestDirectory.get())));
    }

    @Test
    @DisplayName("exit 137 without heap evidence remains only likely OOM")
    void exit137WithoutHeapEvidenceRemainsOnlyLikelyOom() {
        AtomicReference<@Nullable Path> requestDirectory = new AtomicReference<>();
        ForkedWorkerException failure =
                assertThrows(
                        ForkedWorkerException.class,
                        () ->
                                runner(
                                                projectDir,
                                                cacheDir,
                                                fixtureCommand("exit-137", requestDirectory))
                                        .run());

        assertEquals(ExecutorOutcome.LIKELY_OOM, failure.getAttempt().outcome());
        assertEquals(137, failure.getAttempt().exitCode());
        String message = failure.getAttempt().message();
        assertFalse((message != null ? message : "").contains("OutOfMemoryError"));
        assertFalse(Files.exists(notNull(requestDirectory.get())));
    }

    @Test
    @DisplayName("an injected worker start failure is terminal and cleans transport files")
    void anInjectedWorkerStartFailureIsTerminalAndCleansTransportFiles() throws Exception {
        AtomicReference<@Nullable Path> requestDirectory = new AtomicReference<>();
        ForkedWorkerException failure =
                assertThrows(
                        ForkedWorkerException.class,
                        () ->
                                runner(
                                                projectDir,
                                                cacheDir,
                                                request -> {
                                                    requestDirectory.set(
                                                            request.requestDirectory());
                                                    return new WorkerCommand(
                                                            List.of(
                                                                    request.requestDirectory()
                                                                            .resolve(
                                                                                    "missing-worker")
                                                                            .toString()));
                                                })
                                        .run());

        assertEquals(ExecutorOutcome.START_FAILURE, failure.getAttempt().outcome());
        assertEquals("unchanged\n", Files.readString(projectDir.resolve("sample.txt")));
        assertFalse(Files.exists(notNull(requestDirectory.get())));
    }

    @Test
    @DisplayName("two concurrent runs do not overlap a blocking worker")
    void twoConcurrentRunsDoNotOverlapABlockingWorker() throws Exception {
        Path fixtureDir = Files.createTempDirectory("worker-concurrency-");
        Path firstStarted = fixtureDir.resolve("first-started");
        Path secondStarted = fixtureDir.resolve("second-started");
        Path releaseFile = fixtureDir.resolve("release");
        AtomicReference<@Nullable Path> firstRequestDirectory = new AtomicReference<>();
        AtomicReference<@Nullable Path> secondRequestDirectory = new AtomicReference<>();
        CountDownLatch secondRunEntered = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Callable<RunResult> firstTask =
                    () ->
                            runner(
                                            projectDir,
                                            cacheDir,
                                            blockingFixtureCommand(
                                                    firstStarted,
                                                    releaseFile,
                                                    firstRequestDirectory))
                                    .run();
            Future<RunResult> first = executor.submit(firstTask);
            assertTrue(
                    awaitCondition(() -> Files.exists(firstStarted)),
                    "first worker did not begin blocking");

            Callable<RunResult> secondTask =
                    () -> {
                        secondRunEntered.countDown();
                        return runner(
                                        projectDir,
                                        cacheDir,
                                        blockingFixtureCommand(
                                                secondStarted, releaseFile, secondRequestDirectory))
                                .run();
                    };
            Future<RunResult> second = executor.submit(secondTask);
            assertTrue(secondRunEntered.await(5, TimeUnit.SECONDS));
            assertFalse(
                    awaitCondition(Duration.ofMillis(750), () -> Files.exists(secondStarted)),
                    "second worker overlapped the first; removing executionGate must make this"
                            + " fail");

            Files.writeString(releaseFile, "release");
            assertTrue(
                    awaitCondition(() -> Files.exists(secondStarted)),
                    "second worker did not start after the first released the gate");
            assertEquals(
                    ExecutorOutcome.NO_CHANGES,
                    single(first.get(5, TimeUnit.SECONDS).executionDiagnostics().executorAttempts())
                            .outcome());
            assertEquals(
                    ExecutorOutcome.NO_CHANGES,
                    single(
                                    second.get(5, TimeUnit.SECONDS)
                                            .executionDiagnostics()
                                            .executorAttempts())
                            .outcome());
            assertFalse(Files.exists(notNull(firstRequestDirectory.get())));
            assertFalse(Files.exists(notNull(secondRequestDirectory.get())));
        } finally {
            if (!Files.exists(releaseFile)) {
                Files.writeString(releaseFile, "release");
            }
            executor.shutdownNow();
            executor.awaitTermination(5, TimeUnit.SECONDS);
            deleteRecursively(fixtureDir);
        }
    }

    // NOTE(java-port): runner and fixtureCommand were file-private top-level functions shared by
    // the spec and ForkedWorkerFixture; they are package-private here so the fixture can use them.
    static RewriteRunner runner(Path projectDir, Path cacheDir, WorkerCommandFactory factory) {
        return runner(projectDir, cacheDir, factory, null, List.of(), NoOpRunnerLogger.INSTANCE);
    }

    static RewriteRunner runner(
            Path projectDir,
            Path cacheDir,
            WorkerCommandFactory factory,
            @Nullable Duration timeout,
            List<String> workerJvmArgs,
            RunnerLogger logger) {
        RewriteRunner.Builder builder =
                RewriteRunner.builder()
                        .projectDir(projectDir)
                        .activeRecipe("com.example.NeverRuns")
                        .cacheDir(cacheDir)
                        .skipPluginRun(true)
                        .executionMode(ExecutionMode.FORKED)
                        .workerCommandFactory(factory)
                        .logger(logger);
        if (timeout != null) {
            builder.lstWorkerTimeout(timeout);
        }
        if (!workerJvmArgs.isEmpty()) {
            builder.lstWorkerJvmArgs(workerJvmArgs);
        }
        return builder.build();
    }

    static WorkerCommandFactory fixtureCommand(
            String mode, AtomicReference<@Nullable Path> requestDirectory) {
        return fixtureCommand(mode, requestDirectory, request -> List.of());
    }

    static WorkerCommandFactory fixtureCommand(
            String mode,
            AtomicReference<@Nullable Path> requestDirectory,
            Function<WorkerCommandRequest, List<String>> extraArguments) {
        return request -> {
            requestDirectory.set(request.requestDirectory());
            List<String> command = new ArrayList<>();
            command.add(request.javaExecutable().toString());
            command.addAll(request.jvmArgs());
            command.add("-cp");
            command.add(request.classpath());
            command.add(ForkedWorkerFixture.class.getName());
            command.add(mode);
            command.addAll(extraArguments.apply(request));
            return new WorkerCommand(command);
        };
    }

    private static WorkerCommandFactory blockingFixtureCommand(
            Path startedFile, Path releaseFile, AtomicReference<@Nullable Path> requestDirectory) {
        return fixtureCommand(
                "block",
                requestDirectory,
                request ->
                        List.of(
                                request.requestFile().toString(),
                                request.responseFile().toString(),
                                startedFile.toString(),
                                releaseFile.toString()));
    }

    private static List<Long> waitForPids(Path file) throws Exception {
        boolean available =
                awaitCondition(() -> {
                    try {
                        return Files.size(file) > 0;
                    } catch (IOException e) {
                        throw Unchecked.rethrow(e);
                    }
                });
        assertTrue(available, "Fixture did not write process IDs");
        List<Long> pids = new ArrayList<>();
        for (String line : Files.readAllLines(file)) {
            try {
                pids.add(Long.parseLong(line));
            } catch (NumberFormatException ignored) {
                // Kotlin's toLongOrNull skipped lines that are not numbers.
            }
        }
        return pids;
    }

    private static boolean awaitCondition(BooleanSupplier condition) throws InterruptedException {
        return awaitCondition(Duration.ofSeconds(5), condition);
    }

    private static boolean awaitCondition(Duration timeout, BooleanSupplier condition)
            throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            Thread.sleep(10);
        }
        return condition.getAsBoolean();
    }

    private static boolean isAlive(long pid) {
        return ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
    }

    private static <T> T notNull(@Nullable T value) {
        assertNotNull(value);
        return value;
    }

    private static <T> T single(List<T> list) {
        if (list.isEmpty()) {
            throw new NoSuchElementException("List is empty.");
        }
        if (list.size() > 1) {
            throw new IllegalArgumentException("List has more than one element.");
        }
        return list.get(0);
    }

    private static final class CapturingWorkerLogger implements RunnerLogger {
        final ConcurrentLinkedQueue<String> debugMessages = new ConcurrentLinkedQueue<>();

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
            debugMessages.add(message);
        }

        @Override
        public void warn(String message) {
            NoOpRunnerLogger.INSTANCE.warn(message);
        }

        @Override
        public void error(String message, @Nullable Throwable cause) {
            NoOpRunnerLogger.INSTANCE.error(message, cause);
        }
    }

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
                        public FileVisitResult postVisitDirectory(Path dir, IOException exc) {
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
