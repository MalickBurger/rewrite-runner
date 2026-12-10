package io.github.skhokhlov.rewriterunner.execution;

import static io.github.skhokhlov.rewriterunner.execution.WorkerProtocol.WORKER_EVENT_PREFIX;
import static io.github.skhokhlov.rewriterunner.execution.WorkerProtocol.WORKER_PROTOCOL_VERSION;
import static io.github.skhokhlov.rewriterunner.execution.WorkerProtocol.elapsedMillis;
import static io.github.skhokhlov.rewriterunner.execution.WorkerProtocol.phaseFor;
import static io.github.skhokhlov.rewriterunner.execution.WorkerProtocol.resolveWorkerClasspath;
import static io.github.skhokhlov.rewriterunner.execution.WorkerProtocol.sanitize;

import io.github.skhokhlov.rewriterunner.ExecutionDiagnostics;
import io.github.skhokhlov.rewriterunner.ExecutorAttempt;
import io.github.skhokhlov.rewriterunner.ExecutorOutcome;
import io.github.skhokhlov.rewriterunner.LogicalExecutor;
import io.github.skhokhlov.rewriterunner.RunnerLogger;
import io.github.skhokhlov.rewriterunner.Unchecked;
import io.github.skhokhlov.rewriterunner.UsedExecutionStage;
import io.github.skhokhlov.rewriterunner.WorkerCommand;
import io.github.skhokhlov.rewriterunner.WorkerCommandFactory;
import io.github.skhokhlov.rewriterunner.WorkerCommandRequest;
import io.github.skhokhlov.rewriterunner.apply.AppliedChange;
import io.github.skhokhlov.rewriterunner.apply.ApplyFailure;
import io.github.skhokhlov.rewriterunner.apply.ChangeKind;
import io.github.skhokhlov.rewriterunner.apply.WriteOutcome;
import io.github.skhokhlov.rewriterunner.plugin.PluginTempFiles;

import org.jspecify.annotations.Nullable;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Owns the process boundary, framed events, bounded output tails, and private transport cleanup.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public final class ForkedLstExecutor {
    private final RunnerLogger logger;
    private final @Nullable WorkerCommandFactory commandFactory;

    public ForkedLstExecutor(RunnerLogger logger) {
        this(logger, null);
    }

    public ForkedLstExecutor(RunnerLogger logger, @Nullable WorkerCommandFactory commandFactory) {
        this.logger = logger;
        this.commandFactory = commandFactory;
    }

    public ForkedExecutionResult execute(
            ResolvedExecutionRequest request,
            EffectiveJvmArguments jvm,
            @Nullable Duration timeout) {
        long startedAt = System.nanoTime();
        Path protocolDirectory =
                PluginTempFiles.createPrivateTempDirectory("rewrite-runner-worker-");
        Path requestFile =
                PluginTempFiles.createPrivateTempFile(protocolDirectory, "request-", ".json");
        Path responseFile = protocolDirectory.resolve("response.json");
        try {
            try {
                Files.writeString(
                        requestFile, WorkerJson.write(new WorkerRequestEnvelope(toWire(request))));
            } catch (IOException e) {
                throw Unchecked.rethrow(e);
            }
            WorkerCommand command =
                    buildCommand(protocolDirectory, requestFile, responseFile, jvm.args());
            Process process;
            try {
                ProcessBuilder builder =
                        new ProcessBuilder(command.command())
                                .directory(request.projectDir().toFile());
                builder.environment().putAll(command.environment());
                process = builder.start();
            } catch (Throwable t) {
                throw failure(
                        request.scope(),
                        jvm,
                        startedAt,
                        ExecutorOutcome.START_FAILURE,
                        "Could not start LST worker: " + sanitize(t.getMessage()),
                        null,
                        null);
            }
            AtomicReference<@Nullable WorkerHandshake> handshake = new AtomicReference<>();
            AtomicReference<@Nullable String> protocolFailure = new AtomicReference<>();
            BoundedTail stdoutTail = new BoundedTail();
            BoundedTail stderrTail = new BoundedTail();
            Thread stdout =
                    drain(
                            process.getInputStream(),
                            "stdout",
                            stdoutTail,
                            line -> {
                                if (!line.startsWith(WORKER_EVENT_PREFIX)) {
                                    return;
                                }
                                try {
                                    WorkerEvent event =
                                            WorkerJson.read(
                                                    line.substring(WORKER_EVENT_PREFIX.length()),
                                                    WorkerEvent.class);
                                    // NOTE(java-port): a switch (not equals chains) so a null type
                                    // fails as malformed framing, as Kotlin's binding did.
                                    switch (event.type()) {
                                        case "handshake" -> {
                                            @Nullable WorkerHandshake value = event.payload();
                                            if (value == null) {
                                                throw new IllegalStateException(
                                                        "handshake payload missing");
                                            }
                                            if (value.protocolVersion() != WORKER_PROTOCOL_VERSION
                                                    || !value.scopes()
                                                            .contains(request.scope().name())) {
                                                protocolFailure.compareAndSet(
                                                        null,
                                                        "worker protocol version or supported scope"
                                                                + " mismatch");
                                                terminateProcessTree(process);
                                            } else {
                                                handshake.compareAndSet(null, value);
                                            }
                                        }
                                        case "lifecycle" -> {
                                            @Nullable String message = event.message();
                                            if (message != null) {
                                                logger.lifecycle(message);
                                            }
                                        }
                                        case "info" -> {
                                            @Nullable String message = event.message();
                                            if (message != null) {
                                                logger.info(message);
                                            }
                                        }
                                        case "debug" -> {
                                            @Nullable String message = event.message();
                                            if (message != null) {
                                                logger.debug(message);
                                            }
                                        }
                                        case "warn" -> {
                                            @Nullable String message = event.message();
                                            if (message != null) {
                                                logger.warn(message);
                                            }
                                        }
                                        case "error" -> {
                                            @Nullable String message = event.message();
                                            if (message != null) {
                                                logger.error(message);
                                            }
                                        }
                                        default -> {
                                            protocolFailure.compareAndSet(
                                                    null, "unknown worker event type");
                                            terminateProcessTree(process);
                                        }
                                    }
                                } catch (Throwable t) {
                                    protocolFailure.compareAndSet(
                                            null, "malformed worker protocol framing");
                                    terminateProcessTree(process);
                                }
                            });
            Thread stderr = drain(process.getErrorStream(), "stderr", stderrTail, line -> {});

            boolean finished;
            try {
                if (timeout == null) {
                    process.waitFor();
                    finished = true;
                } else {
                    finished =
                            process.waitFor(Math.max(timeout.toMillis(), 1), TimeUnit.MILLISECONDS);
                }
            } catch (InterruptedException interrupted) {
                terminateProcessTree(process);
                Thread.currentThread().interrupt();
                throw Unchecked.rethrow(interrupted);
            }
            if (!finished) {
                terminateProcessTree(process);
                join(stdout, 1_000);
                join(stderr, 1_000);
                throw failure(
                        request.scope(),
                        jvm,
                        startedAt,
                        ExecutorOutcome.TIMEOUT,
                        "LST worker timed out after " + timeout,
                        null,
                        null);
            }
            join(stdout, 1_000);
            join(stderr, 1_000);
            int exitCode = process.exitValue();
            @Nullable String protocolFailureMessage = protocolFailure.get();
            if (protocolFailureMessage != null) {
                throw failure(
                        request.scope(),
                        jvm,
                        startedAt,
                        ExecutorOutcome.PROTOCOL_FAILURE,
                        protocolFailureMessage,
                        process,
                        handshake.get());
            }
            @Nullable WorkerHandshake observed = handshake.get();
            if (observed == null) {
                throw failure(
                        request.scope(),
                        jvm,
                        startedAt,
                        ExecutorOutcome.PROTOCOL_FAILURE,
                        "LST worker did not emit a handshake",
                        process,
                        null);
            }
            if (!Files.exists(responseFile)) {
                ExecutorOutcome failureOutcome = classifyFailure(exitCode, stderrTail.value());
                throw failure(
                        request.scope(),
                        jvm,
                        startedAt,
                        failureOutcome == ExecutorOutcome.FAILED
                                ? ExecutorOutcome.PROTOCOL_FAILURE
                                : failureOutcome,
                        "LST worker exited without a response: " + stderrTail.value(),
                        process,
                        observed);
            }
            WorkerResponseEnvelope response;
            try {
                response =
                        WorkerJson.read(
                                Files.readString(responseFile), WorkerResponseEnvelope.class);
            } catch (Throwable t) {
                throw failure(
                        request.scope(),
                        jvm,
                        startedAt,
                        ExecutorOutcome.PROTOCOL_FAILURE,
                        "Could not read worker response: " + sanitize(t.getMessage()),
                        process,
                        observed);
            }
            if (response.protocolVersion() != WORKER_PROTOCOL_VERSION
                    || !Objects.equals(response.requestId(), request.requestId())) {
                throw failure(
                        request.scope(),
                        jvm,
                        startedAt,
                        ExecutorOutcome.PROTOCOL_FAILURE,
                        "Worker response did not match this request",
                        process,
                        observed);
            }
            @Nullable WorkerOutcomePayload responseOutcome = response.outcome();
            if (!response.success() || responseOutcome == null || exitCode != 0) {
                @Nullable String responseMessage = response.message();
                throw failure(
                        request.scope(),
                        jvm,
                        startedAt,
                        classifyFailure(exitCode, stderrTail.value()),
                        responseMessage != null ? responseMessage : "LST worker failed",
                        process,
                        observed);
            }
            LstExecutionOutcome outcome = toOutcome(responseOutcome);
            return new ForkedExecutionResult(
                    outcome,
                    new ExecutorAttempt(
                            LogicalExecutor.LST_WORKER,
                            phaseFor(request.scope()),
                            ".",
                            process.pid(),
                            jvm.source(),
                            jvm.maximumHeapBytes(),
                            observed.maximumHeapBytes(),
                            elapsedMillis(startedAt),
                            outcome.rawDiffs().isEmpty()
                                    ? ExecutorOutcome.NO_CHANGES
                                    : ExecutorOutcome.SUCCESS,
                            exitCode,
                            null));
        } finally {
            try {
                PluginTempFiles.deleteRecursively(protocolDirectory);
            } catch (Throwable t) {
                logger.warn(
                        "Could not clean up LST worker transport directory: "
                                + sanitize(t.getMessage()));
            }
        }
    }

    private WorkerCommand buildCommand(
            Path directory, Path requestFile, Path responseFile, List<String> jvmArgs) {
        Path javaExecutable =
                Path.of(System.getProperty("java.home"), "bin", isWindows() ? "java.exe" : "java");
        WorkerCommandRequest request =
                new WorkerCommandRequest(
                        javaExecutable,
                        resolveWorkerClasspath(
                                System.getProperty("java.class.path"),
                                Path.of("").toAbsolutePath()),
                        WorkerMain.class.getName(),
                        directory,
                        requestFile,
                        responseFile,
                        jvmArgs);
        @Nullable WorkerCommand created =
                commandFactory != null ? commandFactory.create(request) : null;
        if (created != null) {
            return created;
        }
        List<String> command = new ArrayList<>();
        command.add(javaExecutable.toString());
        command.addAll(jvmArgs);
        command.add("-cp");
        command.add(request.classpath());
        command.add(request.mainClass());
        command.add("--request");
        command.add(requestFile.toString());
        command.add("--response");
        command.add(responseFile.toString());
        return new WorkerCommand(Collections.unmodifiableList(command));
    }

    private ForkedWorkerException failure(
            WorkerScope scope,
            EffectiveJvmArguments jvm,
            long startedAt,
            ExecutorOutcome outcome,
            String message,
            @Nullable Process process,
            @Nullable WorkerHandshake handshake) {
        String sanitized = sanitize(message);
        return new ForkedWorkerException(
                new ExecutorAttempt(
                        LogicalExecutor.LST_WORKER,
                        phaseFor(scope),
                        ".",
                        process != null ? process.pid() : null,
                        jvm.source(),
                        jvm.maximumHeapBytes(),
                        handshake != null ? handshake.maximumHeapBytes() : null,
                        elapsedMillis(startedAt),
                        outcome,
                        process != null && !process.isAlive() ? process.exitValue() : null,
                        sanitized.length() > 2_000 ? sanitized.substring(0, 2_000) : sanitized));
    }

    private Thread drain(
            InputStream input, String tag, BoundedTail tail, Consumer<String> consumer) {
        // NOTE(java-port): Kotlin's thread(start = true, isDaemon = true, name = ...) helper.
        Thread thread =
                new Thread(() -> {
                    try (BufferedReader reader =
                            new BufferedReader(
                                    new InputStreamReader(input, StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            tail.append(line);
                            consumer.accept(line);
                            if (!line.startsWith(WORKER_EVENT_PREFIX)) {
                                logger.debug("[LST worker " + tag + "] " + sanitize(line));
                            }
                        }
                    } catch (Exception e) {
                        // Stream closure is expected during timeout/interruption cleanup.
                    }
                });
        thread.setDaemon(true);
        thread.setName("rewrite-runner-worker-" + tag);
        thread.start();
        return thread;
    }

    // NOTE(java-port): Thread.join declares InterruptedException; Kotlin let it propagate.
    private static void join(Thread thread, long millis) {
        try {
            thread.join(millis);
        } catch (InterruptedException e) {
            throw Unchecked.rethrow(e);
        }
    }

    private static WorkerRequestPayload toWire(ResolvedExecutionRequest request) {
        @Nullable Path rewriteConfig = request.rewriteConfig();
        return new WorkerRequestPayload(
                request.requestId(),
                request.scope().name(),
                request.projectDir().toString(),
                request.activeRecipe(),
                request.recipeArtifacts(),
                rewriteConfig != null ? rewriteConfig.toString() : null,
                request.rewriteConfigContent(),
                request.dryRun(),
                request.excludePaths(),
                request.plainTextMasks(),
                new ArrayList<>(request.protectedPaths()),
                request.cacheDir().toString(),
                request.repositories(),
                request.includeMavenCentral(),
                request.downloadThreads(),
                request.toolConfig().subprocessRunTimeout().toMillis(),
                request.toolConfig().pluginRunTimeout().toMillis(),
                request.resolverConnectTimeout().toMillis(),
                request.resolverRequestTimeout().toMillis(),
                request.parserRegistrations());
    }

    private static LstExecutionOutcome toOutcome(WorkerOutcomePayload payload) {
        Map<Path, String> rawDiffs = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : payload.rawDiffs().entrySet()) {
            rawDiffs.put(Path.of(entry.getKey()), entry.getValue());
        }
        List<Path> changedFiles = new ArrayList<>(payload.changedFiles().size());
        for (String path : payload.changedFiles()) {
            changedFiles.add(Path.of(path));
        }
        return new LstExecutionOutcome(
                Collections.emptyList(),
                rawDiffs,
                changedFiles,
                toDiagnostics(payload.diagnostics()));
    }

    private static ExecutionDiagnostics toDiagnostics(WorkerDiagnosticsPayload payload) {
        @Nullable String stageUsed = payload.stageUsed();
        @Nullable Long estimatedTimeSavedMillis = payload.estimatedTimeSavedMillis();
        List<AppliedChange> successes = new ArrayList<>(payload.writeSuccesses().size());
        for (WorkerAppliedChange it : payload.writeSuccesses()) {
            successes.add(new AppliedChange(ChangeKind.valueOf(it.kind()), it.path()));
        }
        List<ApplyFailure> failures = new ArrayList<>(payload.writeFailures().size());
        for (WorkerApplyFailure it : payload.writeFailures()) {
            failures.add(new ApplyFailure(ChangeKind.valueOf(it.kind()), it.path(), it.cause()));
        }
        return new ExecutionDiagnostics(
                stageUsed != null ? UsedExecutionStage.valueOf(stageUsed) : null,
                payload.resolvedJarCount(),
                payload.parseFailures(),
                payload.parsedFileCount(),
                estimatedTimeSavedMillis != null
                        ? Duration.ofMillis(estimatedTimeSavedMillis)
                        : null,
                new WriteOutcome(successes, failures),
                Collections.emptyList());
    }

    private static ExecutorOutcome classifyFailure(int exitCode, String output) {
        if (WorkerProtocol.containsIgnoreCase(output, "OutOfMemoryError")) {
            return ExecutorOutcome.CONFIRMED_HEAP_OOM;
        } else if (exitCode == 137) {
            return ExecutorOutcome.LIKELY_OOM;
        } else {
            return ExecutorOutcome.FAILED;
        }
    }

    private static void terminateProcessTree(Process process) {
        process.toHandle()
                .descendants()
                .forEach(handle -> {
                    try {
                        handle.destroyForcibly();
                    } catch (Exception ignored) {
                        // NOTE(java-port): runCatching { } — the failure is discarded.
                    }
                });
        try {
            process.destroyForcibly();
        } catch (Exception ignored) {
            // NOTE(java-port): runCatching { } — the failure is discarded.
        }
    }

    private static boolean isWindows() {
        return WorkerProtocol.containsIgnoreCase(System.getProperty("os.name", ""), "win");
    }

    private static final class BoundedTail {
        private final int limit;
        private final StringBuilder value = new StringBuilder();

        BoundedTail() {
            this(8_192);
        }

        BoundedTail(int limit) {
            this.limit = limit;
        }

        synchronized void append(String line) {
            value.append(sanitize(line)).append('\n');
            if (value.length() > limit) {
                value.delete(0, value.length() - limit);
            }
        }

        synchronized String value() {
            String trimmed = value.toString().strip();
            return trimmed.length() > limit ? trimmed.substring(trimmed.length() - limit) : trimmed;
        }
    }
}
