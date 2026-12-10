package io.github.skhokhlov.rewriterunner.execution;

import static io.github.skhokhlov.rewriterunner.execution.WorkerProtocol.WORKER_EVENT_PREFIX;
import static io.github.skhokhlov.rewriterunner.execution.WorkerProtocol.WORKER_PROTOCOL_VERSION;

import io.github.skhokhlov.rewriterunner.ExecutorAttempt;
import io.github.skhokhlov.rewriterunner.ExecutorOutcome;
import io.github.skhokhlov.rewriterunner.NoOpRunnerLogger;
import io.github.skhokhlov.rewriterunner.RunResult;
import io.github.skhokhlov.rewriterunner.WorkerCommandFactory;

import org.jspecify.annotations.Nullable;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/** Java fixture main used only to prove lifecycle behavior across a real process boundary. */
public final class ForkedWorkerFixture {
    private ForkedWorkerFixture() {}

    public static void main(String[] args) throws Exception {
        @Nullable String mode = args.length > 0 ? args[0] : null;
        switch (mode) {
            case "relative-coordinator" -> {
                List<String> inheritedClasspath =
                        Arrays.asList(
                                System.getProperty("java.class.path")
                                        .split(
                                                Pattern.quote(
                                                        String.valueOf(File.pathSeparatorChar)),
                                                -1));
                check(inheritedClasspath.stream().anyMatch(it -> !Path.of(it).isAbsolute()));
                check(inheritedClasspath.stream().anyMatch(it -> Path.of(it).isAbsolute()));
                List<String> expectedEntries = new ArrayList<>();
                for (String entry : inheritedClasspath) {
                    Path path = Path.of(entry);
                    expectedEntries.add(
                            path.isAbsolute() ? entry : path.toAbsolutePath().toString());
                }
                String expectedClasspath = String.join(File.pathSeparator, expectedEntries);
                WorkerCommandFactory factory =
                        request -> {
                            if (!request.classpath().equals(expectedClasspath)) {
                                throw new IllegalStateException(
                                        "WorkerCommandFactory received unresolved classpath: "
                                                + request.classpath());
                            }
                            return ForkedWorkerProtocolLifecycleTest.fixtureCommand(
                                            "classpath-response",
                                            new AtomicReference<>(),
                                            it ->
                                                    List.of(
                                                            it.requestFile().toString(),
                                                            it.responseFile().toString()))
                                    .create(request)
                                    .withEnvironment(Map.of("WORKER_CLASSPATH_PROBE", "kept"));
                        };
                RunResult result =
                        ForkedWorkerProtocolLifecycleTest.runner(
                                        Path.of(args[1]),
                                        Path.of(args[2]),
                                        factory,
                                        Duration.ofSeconds(10),
                                        List.of(),
                                        NoOpRunnerLogger.INSTANCE)
                                .run();
                check(
                        single(result.executionDiagnostics().executorAttempts()).outcome()
                                == ExecutorOutcome.NO_CHANGES);
            }

            case "classpath-response" -> {
                check(Objects.equals(System.getenv("WORKER_CLASSPATH_PROBE"), "kept"));
                emitHandshake();
                writeSuccessfulResponse(Path.of(args[1]), Path.of(args[2]));
            }

            case "incompatible" -> {
                emitHandshake(WORKER_PROTOCOL_VERSION + 1);
                Thread.sleep(Duration.ofMinutes(1).toMillis());
            }

            case "tree" -> {
                Path pidFile = Path.of(requireNotNull(getOrNull(args, 1)));
                Path java =
                        Path.of(
                                System.getProperty("java.home"),
                                "bin",
                                System.getProperty("os.name")
                                                .toLowerCase(Locale.ROOT)
                                                .contains("win")
                                        ? "java.exe"
                                        : "java");
                Process child =
                        new ProcessBuilder(
                                        java.toString(),
                                        "-cp",
                                        System.getProperty("java.class.path"),
                                        ForkedWorkerFixture.class.getName(),
                                        "child")
                                .start();
                Files.writeString(
                        pidFile, ProcessHandle.current().pid() + "\n" + child.pid() + "\n");
                emitHandshake();
                child.waitFor();
            }

            case "child" -> Thread.sleep(Duration.ofMinutes(1).toMillis());

            case "partial-response" -> {
                Path responseFile = Path.of(requireNotNull(getOrNull(args, 1)));
                emitHandshake();
                Files.writeString(responseFile, "{");
            }

            case "missing-response" -> emitHandshake();

            case "incidental-output" -> {
                Path requestFile = Path.of(requireNotNull(getOrNull(args, 1)));
                Path responseFile = Path.of(requireNotNull(getOrNull(args, 2)));
                System.out.println("incidental stdout before framed event");
                System.err.println("incidental stderr");
                emitHandshake();
                System.out.println("incidental stdout after framed event");
                System.out.flush();
                writeSuccessfulResponse(requestFile, responseFile);
            }

            case "oom" -> {
                emitHandshake();
                exhaustHeap();
            }

            case "exit-137" -> {
                emitHandshake();
                Runtime.getRuntime().halt(137);
            }

            case "block" -> {
                Path requestFile = Path.of(requireNotNull(getOrNull(args, 1)));
                Path responseFile = Path.of(requireNotNull(getOrNull(args, 2)));
                Path startedFile = Path.of(requireNotNull(getOrNull(args, 3)));
                Path releaseFile = Path.of(requireNotNull(getOrNull(args, 4)));
                emitHandshake();
                Files.writeString(startedFile, String.valueOf(ProcessHandle.current().pid()));
                while (!Files.exists(releaseFile)) {
                    Thread.sleep(10);
                }
                writeSuccessfulResponse(requestFile, responseFile);
            }

            case null, default -> throw new IllegalStateException("Unknown fixture mode " + mode);
        }
    }

    private static void exhaustHeap() {
        List<byte[]> chunks = new ArrayList<>();
        while (true) {
            chunks.add(new byte[1024 * 1024]);
        }
    }

    private static void writeSuccessfulResponse(Path requestFile, Path responseFile)
            throws Exception {
        WorkerRequestEnvelope request =
                WorkerJson.read(Files.readString(requestFile), WorkerRequestEnvelope.class);
        WorkerResponseEnvelope response =
                new WorkerResponseEnvelope(
                        request.request().requestId(),
                        true,
                        new WorkerOutcomePayload(
                                Map.of(),
                                List.of(),
                                new WorkerDiagnosticsPayload(
                                        null, 0, List.of(), 0, null, List.of(), List.of())));
        Files.writeString(responseFile, WorkerJson.write(response));
    }

    private static void emitHandshake() {
        emitHandshake(WORKER_PROTOCOL_VERSION);
    }

    private static void emitHandshake(int protocolVersion) {
        System.out.println(
                WORKER_EVENT_PREFIX
                        + WorkerJson.write(
                                new WorkerEvent(
                                        "handshake",
                                        new WorkerHandshake(
                                                protocolVersion,
                                                ProcessHandle.current().pid(),
                                                System.getProperty("java.version"),
                                                Runtime.getRuntime().maxMemory(),
                                                Arrays.stream(WorkerScope.values())
                                                        .map(Enum::name)
                                                        .toList()))));
        System.out.flush();
    }

    private static @Nullable String getOrNull(String[] args, int index) {
        return index >= 0 && index < args.length ? args[index] : null;
    }

    private static String requireNotNull(@Nullable String value) {
        if (value == null) {
            throw new IllegalArgumentException("Required value was null.");
        }
        return value;
    }

    private static void check(boolean value) {
        if (!value) {
            throw new IllegalStateException("Check failed.");
        }
    }

    private static ExecutorAttempt single(List<ExecutorAttempt> list) {
        if (list.isEmpty()) {
            throw new NoSuchElementException("List is empty.");
        }
        if (list.size() > 1) {
            throw new IllegalArgumentException("List has more than one element.");
        }
        return list.get(0);
    }
}
