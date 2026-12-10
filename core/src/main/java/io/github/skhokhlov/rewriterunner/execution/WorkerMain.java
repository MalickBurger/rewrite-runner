package io.github.skhokhlov.rewriterunner.execution;

import static io.github.skhokhlov.rewriterunner.execution.WorkerProtocol.WORKER_EVENT_PREFIX;
import static io.github.skhokhlov.rewriterunner.execution.WorkerProtocol.WORKER_PROTOCOL_VERSION;
import static io.github.skhokhlov.rewriterunner.execution.WorkerProtocol.sanitize;

import io.github.skhokhlov.rewriterunner.ExecutionDiagnostics;
import io.github.skhokhlov.rewriterunner.RunnerLogger;
import io.github.skhokhlov.rewriterunner.UsedExecutionStage;
import io.github.skhokhlov.rewriterunner.apply.AppliedChange;
import io.github.skhokhlov.rewriterunner.apply.ApplyFailure;
import io.github.skhokhlov.rewriterunner.config.ExecutionConfig;
import io.github.skhokhlov.rewriterunner.config.ParseConfig;
import io.github.skhokhlov.rewriterunner.config.ToolConfig;
import io.github.skhokhlov.rewriterunner.config.ToolConfigDefaults;
import io.github.skhokhlov.rewriterunner.plugin.PluginTempFiles;

import org.jspecify.annotations.Nullable;

import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Main class launched in a separate JVM. It must never call RewriteRunner.run(). */
public final class WorkerMain {
    private WorkerMain() {}

    public static void main(String[] args) {
        @Nullable String requestArg = valueAfter(args, "--request");
        @Nullable Path requestFile = requestArg != null ? Path.of(requestArg) : null;
        @Nullable String responseArg = valueAfter(args, "--response");
        @Nullable Path responseFile = responseArg != null ? Path.of(responseArg) : null;
        if (requestFile == null || responseFile == null) {
            System.err.println("Worker requires --request and --response");
            return;
        }

        WorkerRequestEnvelope envelope;
        try {
            envelope = WorkerJson.read(Files.readString(requestFile), WorkerRequestEnvelope.class);
        } catch (Throwable t) {
            publishFailure(
                    responseFile, "Could not read worker request: " + sanitize(t.getMessage()));
            return;
        }
        if (envelope.protocolVersion() != WORKER_PROTOCOL_VERSION) {
            publishFailure(
                    responseFile,
                    "Unsupported worker protocol " + envelope.protocolVersion(),
                    envelope.request().requestId());
            return;
        }

        List<String> scopes = new ArrayList<>();
        for (WorkerScope it : WorkerScope.values()) {
            scopes.add(it.name());
        }
        emit(
                new WorkerEvent(
                        "handshake",
                        new WorkerHandshake(
                                WORKER_PROTOCOL_VERSION,
                                ProcessHandle.current().pid(),
                                System.getProperty("java.version"),
                                Runtime.getRuntime().maxMemory(),
                                scopes)));

        try {
            LstExecutionOutcome outcome =
                    new LstExecutionEngine(ProtocolLogger.INSTANCE)
                            .execute(toResolvedRequest(envelope.request()));
            publishResponse(
                    responseFile,
                    new WorkerResponseEnvelope(
                            envelope.request().requestId(), true, toWire(outcome)));
        } catch (Throwable t) {
            publishFailure(responseFile, sanitize(t.getMessage()), envelope.request().requestId());
            System.exit(1);
        }
    }

    private static void emit(WorkerEvent event) {
        System.out.println(WORKER_EVENT_PREFIX + WorkerJson.write(event));
        System.out.flush();
    }

    private static final class ProtocolLogger implements RunnerLogger {
        static final ProtocolLogger INSTANCE = new ProtocolLogger();

        private ProtocolLogger() {}

        @Override
        public void lifecycle(String message) {
            emit(new WorkerEvent("lifecycle", null, sanitize(message)));
        }

        @Override
        public void info(String message) {
            emit(new WorkerEvent("info", null, sanitize(message)));
        }

        @Override
        public void debug(String message) {
            emit(new WorkerEvent("debug", null, sanitize(message)));
        }

        @Override
        public void warn(String message) {
            emit(new WorkerEvent("warn", null, sanitize(message)));
        }

        @Override
        public void error(String message, @Nullable Throwable cause) {
            emit(new WorkerEvent("error", null, sanitize(message)));
        }

        @Override
        public String toString() {
            return "ProtocolLogger";
        }
    }

    // NOTE(java-port): Kotlin's Array.getOrNull(indexOf(option) + 1); an absent option yields
    // index 0, exactly as before.
    private static @Nullable String valueAfter(String[] args, String option) {
        int index = -1;
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals(option)) {
                index = i;
                break;
            }
        }
        int next = index + 1;
        return next >= 0 && next < args.length ? args[next] : null;
    }

    private static void publishFailure(Path responseFile, @Nullable String message) {
        publishFailure(responseFile, message, "unknown");
    }

    private static void publishFailure(
            Path responseFile, @Nullable String message, String requestId) {
        publishResponse(
                responseFile,
                new WorkerResponseEnvelope(
                        requestId, false, null, message != null ? message : "worker failed"));
    }

    private static void publishResponse(Path responseFile, WorkerResponseEnvelope response) {
        try {
            Files.createDirectories(responseFile.getParent());
            Path temporary =
                    PluginTempFiles.createPrivateTempFile(
                            responseFile.getParent(),
                            responseFile.getFileName() + ".tmp-",
                            ".json");
            Files.writeString(temporary, WorkerJson.write(response));
            try {
                Files.move(
                        temporary,
                        responseFile,
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, responseFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Throwable t) {
            System.err.println("Could not publish worker response: " + sanitize(t.getMessage()));
        }
    }

    private static ResolvedExecutionRequest toResolvedRequest(WorkerRequestPayload payload) {
        Duration subprocessTimeout = Duration.ofMillis(payload.subprocessRunTimeoutMillis());
        Duration pluginTimeout = Duration.ofMillis(payload.pluginRunTimeoutMillis());
        Duration resolverConnectTimeout = Duration.ofMillis(payload.resolverConnectTimeoutMillis());
        Duration resolverRequestTimeout = Duration.ofMillis(payload.resolverRequestTimeoutMillis());
        ToolConfig config =
                new ToolConfig(
                        List.of(),
                        payload.cacheDir(),
                        new ParseConfig(payload.excludePaths(), payload.plainTextMasks()),
                        ToolConfigDefaults.INCLUDE_MAVEN_CENTRAL,
                        payload.downloadThreads(),
                        subprocessTimeout,
                        pluginTimeout,
                        ToolConfigDefaults.REWRITE_GRADLE_PLUGIN_VERSION,
                        ToolConfigDefaults.REWRITE_MAVEN_PLUGIN_VERSION,
                        new ExecutionConfig(),
                        resolverConnectTimeout,
                        resolverRequestTimeout,
                        ProtocolLoggerForRequest.INSTANCE);
        @Nullable String rewriteConfig = payload.rewriteConfig();
        return new ResolvedExecutionRequest(
                payload.requestId(),
                WorkerScope.valueOf(payload.scope()),
                Path.of(payload.projectDir()),
                payload.activeRecipe(),
                payload.recipeArtifacts(),
                rewriteConfig != null ? Path.of(rewriteConfig) : null,
                payload.rewriteConfigContent(),
                payload.dryRun(),
                payload.excludePaths(),
                payload.plainTextMasks(),
                new LinkedHashSet<>(payload.protectedPaths()),
                config,
                Path.of(payload.cacheDir()),
                payload.repositories(),
                payload.includeMavenCentral(),
                payload.downloadThreads(),
                resolverConnectTimeout,
                resolverRequestTimeout,
                null,
                payload.parserRegistrations());
    }

    private static final class ProtocolLoggerForRequest implements RunnerLogger {
        static final ProtocolLoggerForRequest INSTANCE = new ProtocolLoggerForRequest();

        private ProtocolLoggerForRequest() {}

        @Override
        public void lifecycle(String message) {}

        @Override
        public void info(String message) {}

        @Override
        public void debug(String message) {}

        @Override
        public void warn(String message) {}

        @Override
        public void error(String message, @Nullable Throwable cause) {}

        @Override
        public String toString() {
            return "ProtocolLoggerForRequest";
        }
    }

    private static WorkerOutcomePayload toWire(LstExecutionOutcome outcome) {
        Map<String, String> rawDiffs = new LinkedHashMap<>();
        for (Map.Entry<Path, String> entry : outcome.rawDiffs().entrySet()) {
            rawDiffs.put(entry.getKey().toString(), entry.getValue());
        }
        List<String> changedFiles = new ArrayList<>(outcome.changedFiles().size());
        for (Path path : outcome.changedFiles()) {
            changedFiles.add(path.toString());
        }
        return new WorkerOutcomePayload(rawDiffs, changedFiles, toWire(outcome.diagnostics()));
    }

    private static WorkerDiagnosticsPayload toWire(ExecutionDiagnostics diagnostics) {
        @Nullable Duration estimatedTimeSaved = diagnostics.estimatedTimeSaved();
        List<WorkerAppliedChange> writeSuccesses = new ArrayList<>();
        for (AppliedChange it : diagnostics.writeOutcome().successes()) {
            writeSuccesses.add(new WorkerAppliedChange(it.kind().name(), it.path()));
        }
        List<WorkerApplyFailure> writeFailures = new ArrayList<>();
        for (ApplyFailure it : diagnostics.writeOutcome().failures()) {
            writeFailures.add(new WorkerApplyFailure(it.kind().name(), it.path(), it.cause()));
        }
        @Nullable UsedExecutionStage stageUsed = diagnostics.stageUsed();
        return new WorkerDiagnosticsPayload(
                stageUsed != null ? stageUsed.name() : null,
                diagnostics.resolvedJarCount(),
                diagnostics.parseFailures(),
                diagnostics.parsedFileCount(),
                estimatedTimeSaved != null ? estimatedTimeSaved.toMillis() : null,
                writeSuccesses,
                writeFailures);
    }
}
